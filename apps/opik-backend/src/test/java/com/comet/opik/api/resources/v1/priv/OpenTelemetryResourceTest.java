package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceThread;
import com.comet.opik.api.TraceThreadStatus;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.attachment.Attachment;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.api.error.InvalidUUIDException.Reason;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.SpanField;
import com.comet.opik.api.filter.SpanFilter;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.DurationUtils;
import com.comet.opik.api.resources.utils.ExpectContinueUpload;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MinIOContainerUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.QuotaLimitTestUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AttachmentResourceClient;
import com.comet.opik.api.resources.utils.resources.OpenTelemetryResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.spans.SpanAssertions;
import com.comet.opik.api.resources.utils.traces.TraceAssertions;
import com.comet.opik.domain.OpenTelemetryMapper;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.TagOperations;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.db.TestUuidV7TimestampValidatorFactory;
import com.comet.opik.infrastructure.db.UuidV7TimestampValidator;
import com.comet.opik.infrastructure.usagelimit.Quota;
import com.comet.opik.utils.AttachmentPayloadUtilsTest;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.google.common.collect.Lists;
import com.google.inject.AbstractModule;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedOutputStream;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.UnknownFieldSet;
import com.google.protobuf.util.JsonFormat;
import com.google.rpc.Status;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.ArrayValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.common.v1.KeyValueList;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpStatus;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.awaitility.Awaitility;
import org.junit.experimental.runners.Enclosed;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.runner.RunWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.QuotaLimitTestUtils.ERR_USAGE_LIMIT_EXCEEDED;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.api.resources.utils.resources.OpenTelemetryResourceClient.parseStatus;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Slf4j
@RunWith(Enclosed.class)
@ExtendWith(DropwizardAppExtensionProvider.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenTelemetryResourceTest {

    public static final String URL_TEMPLATE = "%s/v1/private/otel/v1/traces";
    public static final String API_KEY = UUID.randomUUID().toString();
    public static final String USER = UUID.randomUUID().toString();
    public static final String WORKSPACE_ID = UUID.randomUUID().toString();
    public static final String TEST_WORKSPACE = UUID.randomUUID().toString();
    private static final String BYPASS_WORKSPACE_ID = UUID.randomUUID().toString();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MY_SQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final GenericContainer<?> MINIO_CONTAINER = MinIOContainerUtils.newMinIOContainer();
    private final TimeBasedEpochGenerator UUID_V7_GENERATOR = Generators.timeBasedEpochGenerator();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(REDIS, MY_SQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER, MINIO_CONTAINER)
                .join();
        String minioUrl = "http://%s:%d".formatted(MINIO_CONTAINER.getHost(), MINIO_CONTAINER.getMappedPort(9000));

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MY_SQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);
        MinIOContainerUtils.setupBucketAndCredentials(minioUrl);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MY_SQL_CONTAINER.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        // The allow-list is read from the environment, which a test cannot set, so the
                        // validator is bound with an explicit one instead.
                        .modules(List.of(new AbstractModule() {
                            @Override
                            protected void configure() {
                                bind(UuidV7TimestampValidator.class).toInstance(
                                        TestUuidV7TimestampValidatorFactory.create(BYPASS_WORKSPACE_ID));
                            }
                        }))
                        .isMinIO(true)
                        .minioUrl(minioUrl)
                        .build());
    }

    private String baseURI;
    private ClientSupport client;
    private TraceResourceClient traceResourceClient;
    private OpenTelemetryResourceClient otelResourceClient;
    private SpanResourceClient spanResourceClient;
    private AttachmentResourceClient attachmentResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client) throws SQLException {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;

        log.info(client.toString());

        ClientSupportUtils.config(client);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE);

        this.traceResourceClient = new TraceResourceClient(this.client, baseURI);
        this.otelResourceClient = new OpenTelemetryResourceClient(this.client, baseURI);
        this.spanResourceClient = new SpanResourceClient(this.client, baseURI);
        this.attachmentResourceClient = new AttachmentResourceClient(this.client);
    }

    private ExportTraceServiceRequest exportRequest(List<Span> spans) {
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(spans)))
                .build();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName,
                OpenTelemetryResourceTest.WORKSPACE_ID, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private static ObjectNode withOtelIds(JsonNode metadata, Span otelSpan) {
        return withOtelTraceId(metadata, otelSpan)
                .put("otel.span_id", HexFormat.of().formatHex(otelSpan.getSpanId().toByteArray()));
    }

    private static ObjectNode withOtelTraceId(JsonNode metadata, Span otelSpan) {
        var expected = metadata == null ? JsonUtils.createObjectNode() : ((ObjectNode) metadata).deepCopy();
        return expected.put("otel.trace_id", HexFormat.of().formatHex(otelSpan.getTraceId().toByteArray()));
    }

    /**
     * How the endpoints answer a request carrying nothing to store. Neither case here is a malformed
     * request — both are accepted — so the group is named for what they have in common rather than for an
     * error. Its own nested class rather than more methods in {@code ApiKey}: adding cases there reorders
     * that class's tests, and one of them then failed on state a sibling had seeded, which has nothing to do
     * with what these assert.
     *
     * <p>The null request production sends is not covered here. This harness gives the resource an empty
     * message for a bodiless POST rather than a null, so there is no request it can send that reaches the
     * {@code @NotNull} on the endpoints — and asserting the annotations by reflection would test the
     * implementation rather than the API.
     */
    @Nested
    @DisplayName("Requests with nothing to store:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class NothingToStore {

        private final String okApikey = UUID.randomUUID().toString();

        @Test
        @DisplayName("do not answer 500 when the request carries no body at all")
        void testOtelRequestWithoutABody() {
            // The shape production sends: a POST with a content type but no entity. It used to answer 500 —
            // the reader produced an empty request, which reached SpanService's non-empty precondition.
            // Answered as an empty export here.
            //
            // Production also reaches this endpoint with a null request, which is what raised the NPE
            // parseAndStoreSpans' @NonNull threw. This harness never produces that null — Jersey hands the
            // resource an empty message instead — so the guard for it is not asserted here.
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            otelResourceClient.exportWithoutBody("application/x-protobuf", workspaceName, okApikey,
                    HttpStatus.SC_OK);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("batchesWithoutSpans")
        @DisplayName("accept a batch that carries no spans, whichever way it is empty")
        void testOtelRequestWithEmptyBatch(String shape, String mediaType, Entity<?> payload) {
            // OTLP treats an export with no spans as valid. It used to reach SpanService, whose non-empty
            // precondition surfaced it to the exporter as a 500.
            //
            // The three shapes matter: a batch can be empty at the request, at a ResourceSpans, or at a
            // ScopeSpans, and only the last two distinguish the check that walks into the batch from one
            // that just asks whether the resource-spans list is empty.
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);

            otelResourceClient.exportTraces(payload, mediaType, projectName, workspaceName, okApikey,
                    HttpStatus.SC_OK);

            // What the empty export must NOT do — create the project — is not asserted here, and it is
            // worth saying why rather than leaving a silent gap. Reading the project store needs
            // PROJECT_DATA_VIEW, which this class's auth mock does not grant, and reading traces by project
            // name answers 400 when the project is absent, so neither reads cleanly as "nothing was
            // created". The short-circuit sits before getOrCreate for that reason; it wants an assertion
            // from a class whose auth mock can see projects.
        }

        Stream<Arguments> batchesWithoutSpans() {
            var noScopeSpans = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder().build())
                    .build();
            var noSpans = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().build())
                            .build())
                    .build();

            // The protobuf encoding of an entirely empty request is zero bytes, and a zero-length entity
            // leaves the shared test client's connection in a state that makes Jetty reject the *next*
            // request with "400 No URI". That shape is what testOtelRequestWithoutABody covers instead, so
            // it is left to that test rather than sent from here; json carries it as "{}".
            return Stream.of(
                    arguments("protobuf, resource spans with no scope spans", "application/x-protobuf",
                            Entity.entity(noScopeSpans.toByteArray(), "application/x-protobuf")),
                    arguments("protobuf, scope spans with no spans", "application/x-protobuf",
                            Entity.entity(noSpans.toByteArray(), "application/x-protobuf")),
                    arguments("json, no resource spans", MediaType.APPLICATION_JSON, Entity.json("{}")),
                    arguments("json, resource spans with no scope spans", MediaType.APPLICATION_JSON,
                            Entity.json("{\"resourceSpans\":[{}]}")),
                    arguments("json, scope spans with no spans", MediaType.APPLICATION_JSON,
                            Entity.json("{\"resourceSpans\":[{\"scopeSpans\":[{}]}]}")));
        }

    }

    @Nested
    @DisplayName("Malformed requests:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class MalformedRequests {

        private final String okApikey = UUID.randomUUID().toString();

        @Test
        @DisplayName("answer 400, not 500, when the protobuf body cannot be parsed")
        void testOtelRequestWithInvalidProtobuf() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            // A zero byte where a field tag is expected: the parse failure seen from exporters in production.
            var payload = Entity.entity(new byte[]{0}, "application/x-protobuf");
            var expectedError = Status.newBuilder()
                    .setMessage("Invalid Protobuf message, error: 'Protocol message contained an invalid tag (zero).'")
                    .build();

            otelResourceClient.exportProtobufTraces(payload, projectName, workspaceName, okApikey,
                    HttpStatus.SC_BAD_REQUEST, expectedError);
        }

        Stream<Arguments> invalidJsonBodies() {
            return Stream.of(
                    arguments("not valid JSON", "{",
                            "Unexpected end-of-input: expected close marker for Object (start marker at [Source: "
                                    + "REDACTED (`StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION` disabled); line: 1, "
                                    + "column: 1])"),
                    arguments("valid JSON that does not fit the OTLP message", "{\"unknownField\":1}",
                            "Cannot find field: unknownField in message "
                                    + "opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("invalidJsonBodies")
        @DisplayName("answer 400, not 500, when the JSON body cannot be parsed")
        void testOtelRequestWithInvalidJson(String description, String body, String parserError) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var expectedError = new ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                    "Invalid JSON message, error: '%s'".formatted(parserError));

            otelResourceClient.exportJsonTraces(Entity.json(body), projectName, workspaceName, okApikey,
                    HttpStatus.SC_BAD_REQUEST, expectedError);
        }

        @Test
        @DisplayName("answer an oversized protobuf body, rejected before the resource, with a protobuf 413")
        void testOtelRequestOverSizeLimit() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var oversizedPayload = new byte[51 * 1024 * 1024]; // over the 50MB test cap
            var expectedError = Status.newBuilder()
                    .setMessage("Request body exceeds the maximum allowed size of 52428800 bytes")
                    .build();

            // The default client streams chunked, with no Content-Length, which bypasses RequestSizeLimitFilter.
            var actualResponse = ExpectContinueUpload.post(
                    URI.create(URL_TEMPLATE.formatted(baseURI)),
                    Map.of(HttpHeaders.CONTENT_TYPE, "application/x-protobuf",
                            HttpHeaders.ACCEPT, "application/x-protobuf",
                            HttpHeaders.AUTHORIZATION, okApikey,
                            WORKSPACE_HEADER, workspaceName),
                    oversizedPayload);

            assertThat(actualResponse.statusCode()).isEqualTo(HttpStatus.SC_REQUEST_TOO_LONG);
            assertThat(actualResponse.headers().firstValue(HttpHeaders.CONTENT_TYPE).map(MediaType::valueOf)
                    .map(MediaType::toString)).hasValue("application/x-protobuf");
            assertThat(parseStatus(actualResponse.body())).isEqualTo(expectedError);
        }
    }

    /**
     * The OTLP body carries the size limits of {@code /v1/private/traces/batch}: Content-Length up to
     * maxRequestSizeBytes (50MB here), inflated body up to maxDocumentLength (256MB here). A gzip body has no
     * Content-Length once Jetty inflates it, so only the inflated limit applies to it, in either encoding.
     */
    @Nested
    @DisplayName("Payload size limit:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class PayloadSizeLimit {

        private static final int MAX_DOCUMENT_LENGTH = 268435456;
        private static final int PADDING_FIELD_NUMBER = 1000;

        private final String okApikey = UUID.randomUUID().toString();

        @Test
        @DisplayName("store a gzip protobuf batch that inflates to exactly the document length limit")
        void testOtelGzipProtobufRequestAtDocumentLengthLimit() throws IOException {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(36));
            var name = "span-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(12));
            var startTime = Instant.ofEpochMilli(System.currentTimeMillis() - 1_000);
            var endTime = startTime.plusMillis(500);
            var otelTraceId = idBytes();
            var otelSpanId = idBytes();
            var span = Span.newBuilder()
                    .setName(name)
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(otelSpanId))
                    .setStartTimeUnixNano(startTime.toEpochMilli() * 1_000_000L)
                    .setEndTimeUnixNano(endTime.toEpochMilli() * 1_000_000L)
                    .build();
            var request = paddedTo(MAX_DOCUMENT_LENGTH, ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(span))));
            var expectedTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, startTime.toEpochMilli());
            var expectedSpan = com.comet.opik.api.Span.builder()
                    .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpanId, startTime.toEpochMilli()))
                    .traceId(expectedTraceId)
                    .name(name)
                    .type(SpanType.general)
                    .source(Source.SDK)
                    .startTime(startTime)
                    .endTime(endTime)
                    .metadata(withOtelIds(null, span))
                    .environment("")
                    .build();
            var expectedTrace = Trace.builder()
                    .id(expectedTraceId)
                    .name(name)
                    .startTime(startTime)
                    .endTime(endTime)
                    .metadata(withOtelTraceId(null, span))
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();

            var actualResponse = postGzip("application/x-protobuf", projectName, workspaceName, request);

            assertThat(actualResponse.statusCode()).isEqualTo(HttpStatus.SC_OK);
            assertThat(traceResourceClient.getById(expectedTraceId, workspaceName, okApikey))
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);
            assertThat(spanResourceClient.getByTraceIdAndProject(expectedTraceId, projectName, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan));
        }

        @Test
        @DisplayName("answer a protobuf 413 when a gzip protobuf batch inflates one byte past the document length limit")
        void testOtelGzipProtobufRequestOverDocumentLengthLimit() throws IOException {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(36));
            var request = paddedTo(MAX_DOCUMENT_LENGTH + 1, ExportTraceServiceRequest.newBuilder());
            var expectedError = Status.newBuilder()
                    .setMessage("Request payload exceeds the maximum allowed size.")
                    .build();

            var actualResponse = postGzip("application/x-protobuf", projectName, workspaceName, request);

            assertThat(actualResponse.statusCode()).isEqualTo(HttpStatus.SC_REQUEST_TOO_LONG);
            assertThat(actualResponse.headers().firstValue(HttpHeaders.CONTENT_TYPE).map(MediaType::valueOf)
                    .map(MediaType::toString)).hasValue("application/x-protobuf");
            assertThat(parseStatus(actualResponse.body())).isEqualTo(expectedError);
        }

        @Test
        @DisplayName("answer 413, not 400, when a gzip JSON batch inflates past the document length limit")
        void testOtelGzipJsonRequestOverDocumentLengthLimit() throws IOException {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(36));
            // Valid OTLP JSON, padded with whitespace past the limit.
            var compressed = new ByteArrayOutputStream();
            try (var gzipStream = new GZIPOutputStream(compressed)) {
                gzipStream.write("{\"resourceSpans\":[]".getBytes(StandardCharsets.UTF_8));
                var padding = " ".repeat(1024 * 1024).getBytes(StandardCharsets.UTF_8);
                for (int written = 0; written <= MAX_DOCUMENT_LENGTH; written += padding.length) {
                    gzipStream.write(padding);
                }
                gzipStream.write("}".getBytes(StandardCharsets.UTF_8));
            }
            var expectedError = new ErrorMessage(HttpStatus.SC_REQUEST_TOO_LONG,
                    "Request payload exceeds the maximum allowed size.");

            var actualResponse = post(MediaType.APPLICATION_JSON, projectName, workspaceName,
                    compressed.toByteArray());

            assertThat(actualResponse.statusCode()).isEqualTo(HttpStatus.SC_REQUEST_TOO_LONG);
            assertThat(JsonUtils.getMapper().readValue(actualResponse.body(), ErrorMessage.class))
                    .isEqualTo(expectedError);
        }

        private byte[] idBytes() {
            return TestIdGeneratorFactory.create().generateId().toString().getBytes(StandardCharsets.UTF_8);
        }

        /** Pads the request with an unknown field, which the parser keeps and ingestion ignores. */
        private ExportTraceServiceRequest paddedTo(int size, ExportTraceServiceRequest.Builder builder) {
            int unpadded = builder.build().getSerializedSize();
            // Tag (2 bytes for field 1000) plus the length varint (4 bytes for 2MB to 256MB) precede the padding.
            int paddingLength = size - unpadded - CodedOutputStream.computeTagSize(PADDING_FIELD_NUMBER) - 4;
            var request = builder.setUnknownFields(UnknownFieldSet.newBuilder()
                    .addField(PADDING_FIELD_NUMBER, UnknownFieldSet.Field.newBuilder()
                            .addLengthDelimited(ByteString.copyFrom(new byte[paddingLength]))
                            .build())
                    .build())
                    .build();
            assertThat(request.getSerializedSize()).isEqualTo(size);
            return request;
        }

        private HttpResponse<byte[]> postGzip(String mediaType, String projectName, String workspaceName,
                ExportTraceServiceRequest request) throws IOException {
            var compressed = new ByteArrayOutputStream();
            try (var gzipStream = new GZIPOutputStream(compressed)) {
                request.writeTo(gzipStream);
            }
            return post(mediaType, projectName, workspaceName, compressed.toByteArray());
        }

        private HttpResponse<byte[]> post(String mediaType, String projectName, String workspaceName,
                byte[] gzipBody) {
            return ExpectContinueUpload.post(
                    URI.create(URL_TEMPLATE.formatted(baseURI)),
                    Map.of(HttpHeaders.CONTENT_TYPE, mediaType,
                            HttpHeaders.ACCEPT, mediaType,
                            HttpHeaders.CONTENT_ENCODING, "gzip",
                            HttpHeaders.AUTHORIZATION, okApikey,
                            WORKSPACE_HEADER, workspaceName,
                            RequestContext.PROJECT_NAME, projectName),
                    gzipBody);
        }
    }

    @Nested
    @DisplayName("Usage limit:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UsageLimit {

        private final String apiKey = UUID.randomUUID().toString();

        Stream<Arguments> quotasByContentType() {
            return Stream.of("application/x-protobuf", MediaType.APPLICATION_JSON)
                    .flatMap(mediaType -> QuotaLimitTestUtils.quotaLimitsTestProvider()
                            .map(args -> arguments(mediaType, args.get()[0], args.get()[1])));
        }

        @ParameterizedTest(name = "{0}, quotas {1}, limit reached {2}")
        @MethodSource("quotasByContentType")
        @DisplayName("reject ingestion with 402 once the span quota is reached")
        void testOtelIngestionRespectsSpanQuota(String mediaType, List<Quota> quotas, boolean isLimitReached) {
            var workspaceName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName,
                    UUID.randomUUID().toString(), USER, quotas);

            // OTel trace and span ids are 128-bit and 64-bit
            var otelTraceId = RandomUtils.insecure().randomBytes(16);
            var startTimeMs = System.currentTimeMillis() - 1_000;

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .addSpans(Span.newBuilder()
                                            .setName("span")
                                            .setTraceId(ByteString.copyFrom(otelTraceId))
                                            .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                                            .setStartTimeUnixNano(startTimeMs * 1_000_000L)
                                            .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                                            .build())
                                    .build())
                            .build())
                    .build();
            Entity<?> payload = MediaType.APPLICATION_JSON.equals(mediaType)
                    ? Entity.json(toJson(request))
                    : Entity.entity(request.toByteArray(), mediaType);

            try (var response = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request(mediaType)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(payload)) {

                if (isLimitReached) {
                    assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_PAYMENT_REQUIRED);
                    if (MediaType.APPLICATION_JSON.equals(mediaType)) {
                        assertThat(response.readEntity(ErrorMessage.class))
                                .isEqualTo(new ErrorMessage(HttpStatus.SC_PAYMENT_REQUIRED, ERR_USAGE_LIMIT_EXCEEDED));
                    } else {
                        assertThat(response.getMediaType().toString()).isEqualTo("application/x-protobuf");
                        assertThat(parseStatus(response))
                                .isEqualTo(Status.newBuilder().setMessage(ERR_USAGE_LIMIT_EXCEEDED).build());
                    }
                    return;
                }
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            }

            // below the limit, ingestion must actually go through and store the span
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, startTimeMs);
            var spanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    ProjectService.DEFAULT_PROJECT, workspaceName, apiKey);
            assertThat(spanPage.content()).extracting(span -> span.name()).containsExactly("span");
        }

        private String toJson(ExportTraceServiceRequest request) {
            try {
                return JsonFormat.printer().print(request);
            } catch (InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Nested
    @DisplayName("Required permissions:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RequiredPermissionsTest {

        private final String apiKey = UUID.randomUUID().toString();

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"application/x-protobuf", MediaType.APPLICATION_JSON})
        @DisplayName("reject the export with 403 when TRACE_SPAN_THREAD_LOG is denied")
        void testOtelExportReturnsForbiddenWhenLogPermissionDenied(String mediaType) {
            var workspaceName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue());

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .addSpans(Span.newBuilder()
                                            .setName("span-" + RandomStringUtils.secure().nextAlphanumeric(16))
                                            .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                                            .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                                            .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                                            .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                                            .build())
                                    .build())
                            .build())
                    .build();
            Entity<?> payload = MediaType.APPLICATION_JSON.equals(mediaType)
                    ? Entity.json(toJson(request))
                    : Entity.entity(request.toByteArray(), mediaType);
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(32);

            otelResourceClient.exportTraces(payload, mediaType, projectName, workspaceName, apiKey,
                    HttpStatus.SC_FORBIDDEN);
        }

        private String toJson(ExportTraceServiceRequest request) {
            try {
                return JsonFormat.printer().print(request);
            } catch (InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private final String fakeApikey = UUID.randomUUID().toString();
        private final String okApikey = UUID.randomUUID().toString();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(okApikey, null, true, null),
                    arguments(okApikey, "Demo Project", true, null),
                    arguments(fakeApikey, null, false, UNAUTHORIZED_RESPONSE),
                    arguments("", null, false, NO_API_KEY_RESPONSE));
        }

        @BeforeEach
        void setUp() {
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(fakeApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized().withHeader("Content-Type", MediaType.APPLICATION_JSON)
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE,
                                                    401)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("ingest otel traces via protobuf")
        void testOtelProtobufRequests(String apiKey, String projectName, boolean expected,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes(); // otel uses 128-bit, but it doesnt matter
            var parentSpanId = UUID.randomUUID().toString().getBytes();// otel uses  64-bit, but it doesnt matter

            // creates a batch with parent + 4-9 spans
            var otelSpans = new ArrayList<Span>();
            otelSpans.add(Span.newBuilder()
                    .setName("parent span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build());

            var batchSize = RandomUtils.insecure().randomInt(4, 9);
            IntStream.range(0, batchSize)
                    .mapToObj(i -> Span.newBuilder()
                            .setName("span " + i)
                            .setTraceId(ByteString.copyFrom(otelTraceId))
                            .setParentSpanId(ByteString.copyFrom(parentSpanId))
                            .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                            .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                            .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                            .build())
                    .forEach(otelSpans::add);

            // split batch in 2 small batches so we can test redis trace id mapping
            // lets shuffle th
            var otelSpansBatch1 = otelSpans.subList(0, batchSize / 2);
            Collections.shuffle(otelSpansBatch1);
            var otelSpansBatch2 = otelSpans.subList(batchSize / 2, batchSize);
            Collections.shuffle(otelSpansBatch2);

            // opik trace id should be created with the earliest timestamp in the batch;
            // we use batch as it's the first server will receive
            var minTimestamp = otelSpansBatch1.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo)
                    .orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);
            var expectedOpikParentSpanId = OpenTelemetryMapper.convertOtelIdToUUIDv7(parentSpanId, minTimestampMs);

            var expectedError = errorMessage == null
                    ? null
                    : Status.newBuilder().setMessage(errorMessage.getMessage()).build();

            // send batch with the half the spans
            sendProtobufTraces(otelSpansBatch1, projectName, workspaceName, apiKey, expected, expectedError);
            // send another
            sendProtobufTraces(otelSpansBatch2, projectName, workspaceName, apiKey, expected, expectedError);

            if (expected) {
                // the otel span batch should have created a trace with this expect traceId. Check it.
                Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, apiKey);
                assertThat(trace.id()).isEqualTo(expectedOpikTraceId);

                var projectNameOrDefault = StringUtils.isNotEmpty(projectName)
                        ? projectName
                        : ProjectService.DEFAULT_PROJECT;

                // the otel span batch should have created spans with this expected traceId. Check it.
                var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                        projectNameOrDefault,
                        workspaceName, apiKey);

                assertThat(generatedSpanPage.size()).isEqualTo(otelSpansBatch1.size() + otelSpansBatch2.size());

                // in the test we have root span and 1st level spans, so check if our calculated parent span appears
                generatedSpanPage.content().forEach(span -> {
                    if (span.parentSpanId() != null) {
                        assertThat(span.parentSpanId()).isEqualTo(expectedOpikParentSpanId);
                    } else {
                        assertThat(span.id()).isEqualTo(expectedOpikParentSpanId);
                    }
                });

            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("ingest otel traces via json")
        void testOtelJsonRequests(String apiKey, String projectName, boolean expected,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            // using example payload from integration; it will be protobuffed when ingested,
            // so we just need to make sure the parsing works
            String payload2 = "{\"resourceSpans\":[{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"my-service\"}}]},\"scopeSpans\":[{\"spans\":[{\"traceId\":\"%s\",\"spanId\":\"%s\",\"name\":\"example-span\",\"kind\":\"SPAN_KIND_SERVER\",\"startTimeUnixNano\":\"%d\",\"endTimeUnixNano\":\"1623456790000000000\"}]}]}]}";

            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            String otelTraceId = Base64.getEncoder().encodeToString(UUID.randomUUID().toString().getBytes());
            String spanId = Base64.getEncoder().encodeToString(UUID.randomUUID().toString().getBytes());
            long startTimeUnixNano = System.currentTimeMillis() * 1_000_000;

            String injectedPayload = String.format(payload2, otelTraceId, spanId, startTimeUnixNano);

            Entity<String> payload = Entity.json(injectedPayload);

            sendBatch(payload, projectName, workspaceName, apiKey, expected, errorMessage);
        }

        void sendBatch(Entity<?> payload, String projectName, String workspaceName, String apiKey,
                boolean expected, ErrorMessage errorMessage) {
            sendBatch(payload, MediaType.APPLICATION_JSON, projectName, workspaceName, apiKey,
                    expected ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED, errorMessage);
        }

        void sendBatch(Entity<?> payload, String mediaType, String projectName, String workspaceName, String apiKey,
                int expectedStatus, ErrorMessage expectedError) {

            var requestBuilder = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request(mediaType)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName);

            if (StringUtils.isNotEmpty(projectName)) {
                requestBuilder.header(RequestContext.PROJECT_NAME, projectName);
            }

            try (Response actualResponse = requestBuilder.post(payload)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);

                if (expectedError != null) {
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(expectedError);
                }
            }
        }

        void sendProtobufTraces(List<Span> otelSpans, String projectName, String workspaceName, String apiKey,
                boolean expected, Status expectedError) {
            sendProtobufTraces(otelSpans, projectName, workspaceName, apiKey,
                    expected ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED, expectedError);
        }

        void sendProtobufTraces(List<Span> otelSpans, String projectName, String workspaceName, String apiKey,
                int expectedStatus, Status expectedError) {

            var protoBuilder = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(otelSpans).build())
                            .build())
                    .build();

            byte[] requestProtobufBytes = protoBuilder.toByteArray();
            var payload = Entity.entity(requestProtobufBytes, "application/x-protobuf");

            otelResourceClient.exportProtobufTraces(payload, projectName, workspaceName, apiKey, expectedStatus,
                    expectedError);
        }

        @ParameterizedTest
        @ValueSource(strings = {"gen_ai.request.model", "gen_ai.response.model", "gen_ai.request_model",
                "gen_ai.response_model"})
        void testRuleMapping(String modelKey) {
            String randomKeyArray = UUID.randomUUID().toString();
            String randomKeyJson = UUID.randomUUID().toString();
            String randomKeyInt = UUID.randomUUID().toString();

            var attributes = List.of(
                    KeyValue.newBuilder().setKey("gen_ai.system")
                            .setValue(AnyValue.newBuilder().setStringValue("openai"))
                            .build(),
                    KeyValue.newBuilder().setKey(modelKey).setValue(AnyValue.newBuilder().setStringValue("gpt-4o"))
                            .build(),
                    KeyValue.newBuilder().setKey("code.line").setValue(AnyValue.newBuilder().setIntValue(11)).build(),
                    KeyValue.newBuilder().setKey("input")
                            .setValue(AnyValue.newBuilder().setStringValue("{\"key\": \"value\"}")).build(),
                    KeyValue.newBuilder().setKey("tools")
                            .setValue(AnyValue.newBuilder().setStringValue("[\"key\", \"value\"]")).build(),
                    KeyValue.newBuilder().setKey("all_messages")
                            .setValue(AnyValue.newBuilder().setStringValue("[\"key\", \"value\"]")).build(),
                    KeyValue.newBuilder().setKey("tool_responses")
                            .setValue(AnyValue.newBuilder().setStringValue("[\"key\", \"value\"]")).build(),

                    KeyValue.newBuilder().setKey("smolagents.single")
                            .setValue(AnyValue.newBuilder().setStringValue("value")).build(),
                    KeyValue.newBuilder().setKey("smolagents.node")
                            .setValue(AnyValue.newBuilder().setStringValue("{\"key\": \"value\"}")).build(),
                    KeyValue.newBuilder().setKey("smolagents.array")
                            .setValue(AnyValue.newBuilder().setStringValue("[\"key\", \"value\"]")).build(),

                    KeyValue.newBuilder().setKey(randomKeyArray)
                            .setValue(AnyValue.newBuilder().setStringValue("[\"key\", \"value\"]")).build(),
                    KeyValue.newBuilder().setKey(randomKeyJson)
                            .setValue(AnyValue.newBuilder().setStringValue("{\"key\": \"value\"}")).build(),
                    KeyValue.newBuilder().setKey(randomKeyInt)
                            .setValue(AnyValue.newBuilder().setIntValue(3)).build(),

                    KeyValue.newBuilder().setKey("opik.tags")
                            .setValue(AnyValue.newBuilder()
                                    .setStringValue("[\"machine-learning\", \"nlp\", \"chatbot\"]").build())
                            .build(),
                    KeyValue.newBuilder().setKey("opik.metadata")
                            .setValue(AnyValue.newBuilder().setStringValue("{\"foo\": \"bar\"}").build()).build(),
                    KeyValue.newBuilder().setKey("opik.metadata.inline")
                            .setValue(AnyValue.newBuilder().setStringValue("inline_value").build()).build());

            var spanBuilder = com.comet.opik.api.Span.builder()
                    .id(UUID.randomUUID())
                    .traceId(UUID.randomUUID())
                    .projectId(UUID.randomUUID())
                    .startTime(Instant.now());

            OpenTelemetryMapper.enrichSpanWithAttributes(spanBuilder, attributes, null, null);

            var span = spanBuilder.build();

            // checks key-values - we know there are no rules associated with
            assertThat(span.input().get(randomKeyArray)).size().isEqualTo(2);
            assertThat(span.input().get(randomKeyJson).get("key").asText()).isEqualTo("value");
            assertThat(span.input().get(randomKeyInt).asInt()).isEqualTo(3);

            // checks key-values with rules
            assertThat(span.model()).isEqualTo("gpt-4o");
            assertThat(span.provider()).isEqualTo("openai");
            assertThat(span.type()).isEqualTo(SpanType.llm);

            assertThat(span.metadata().get("line").asInt()).isEqualTo(11);
            assertThat(span.metadata().get("single").asText()).isEqualTo("value");
            assertThat(span.metadata().get("node").get("key").asText()).isEqualTo("value");
            assertThat(span.metadata().get("array").isArray()).isTrue();

            assertThat(span.input().get("key").asText()).isEqualTo("value");
            assertThat(span.input().get("tools").isArray()).isEqualTo(Boolean.TRUE);
            assertThat(span.input().get("all_messages").isArray()).isEqualTo(Boolean.TRUE);

            assertThat(span.output().get("tool_responses").isArray()).isEqualTo(Boolean.TRUE);

            // checks key-values for tags
            assertThat(span.tags()).isNotEmpty();
            assertThat(span.tags()).contains("machine-learning", "nlp", "chatbot");

            // check metadata
            assertThat(span.metadata()).isNotEmpty();
            assertThat(span.metadata().get("foo").asText()).isEqualTo("bar");
            assertThat(span.metadata().get("inline").asText()).isEqualTo("inline_value");
        }

        Stream<Arguments> testProviderVocabularyIsAliasedAndPriced() {
            return Stream.of(
                    // The OPIK-7717 report: stored verbatim, 'vertex_ai' matched no price row and cost 0.
                    arguments("vertex_ai", "gen_ai.system", "vertex_ai", "gemini-3.1-flash-lite", null,
                            "google_vertexai"),
                    arguments("gcp.gemini", "gen_ai.system", "gcp.gemini", "gemini-2.5-flash", null, "google_ai"),
                    arguments("aws.bedrock", "gen_ai.system", "aws.bedrock",
                            "anthropic.claude-3-5-sonnet-20241022-v2:0", null, "bedrock"),
                    arguments("az.ai.openai", "gen_ai.system", "az.ai.openai", "gpt-4o", null, "azure"),
                    arguments("mistral_ai", "gen_ai.system", "mistral_ai", "mistral-large-latest", null, "mistral"),
                    arguments("x_ai", "gen_ai.system", "x_ai", "grok-4.3", null, "xai"),
                    // gen_ai.provider.name replaced gen_ai.system and was previously not read at all.
                    arguments("gen_ai.provider.name", "gen_ai.provider.name", "gcp.vertex_ai",
                            "gemini-3.1-flash-lite", null, "google_vertexai"),
                    // Names no backend on its own, so it is resolved from the endpoint host instead.
                    arguments("google + vertex host", "gen_ai.system", "google", "gemini-2.5-flash-lite",
                            "us-east1-aiplatform.googleapis.com", "google_vertexai"),
                    // Vertex also serves Claude, which Opik prices under a different provider than
                    // the Gemini rows — so the Vertex alias alone would still leave this span at $0.
                    arguments("vertex_ai + claude", "gen_ai.system", "vertex_ai", "claude-haiku-4-5", null,
                            "anthropic_vertexai"),
                    // #7772: an OpenAI-compatible SDK pointed at Cerebras reports its API host. The span keeps
                    // the host as sent and is priced under the provider the host names.
                    arguments("api.cerebras.ai", "gen_ai.system", "api.cerebras.ai", "llama-3.3-70b", null,
                            "api.cerebras.ai"));
        }

        @ParameterizedTest(name = "OTel provider {0} is stored as {5} and priced")
        @MethodSource
        @DisplayName("test OTel provider vocabulary is aliased and priced on ingestion")
        void testProviderVocabularyIsAliasedAndPriced(String testName, String providerAttribute,
                String reportedProvider, String model, String serverAddress, String expectedProvider) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();

            var otelSpanBuilder = Span.newBuilder()
                    .setName("llm call")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute(providerAttribute, reportedProvider))
                    .addAttributes(stringAttribute("gen_ai.request.model", model))
                    .addAttributes(intAttribute("gen_ai.usage.input_tokens", 1_000))
                    .addAttributes(intAttribute("gen_ai.usage.output_tokens", 500));

            if (serverAddress != null) {
                otelSpanBuilder.addAttributes(stringAttribute("server.address", serverAddress));
            }

            var otelSpans = List.of(otelSpanBuilder.build());

            var minTimestampMs = Duration.ofNanos(otelSpans.getFirst().getStartTimeUnixNano()).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            var spanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId, "Test Project",
                    workspaceName, okApikey);
            assertThat(spanPage.content()).hasSize(1);

            var persistedSpan = spanPage.content().getFirst();

            assertThat(persistedSpan.provider())
                    .as("provider stored for %s=%s", providerAttribute, reportedProvider)
                    .isEqualTo(expectedProvider);

            // Cost is computed once at ingestion from the stored provider, so an unmapped provider
            // persists as a $0 span rather than failing loudly.
            assertThat(persistedSpan.totalEstimatedCost())
                    .as("cost stored for model %s under provider %s", model, expectedProvider)
                    .isNotNull()
                    .isGreaterThan(BigDecimal.ZERO);
        }

        static Stream<Arguments> testReportedCostWithCurrencyIsAcceptedAndStored() {
            return Stream.of(
                    arguments("cost + currency", "gen_ai.usage.cost", false),
                    arguments("amount + currency + source", "gen_ai.usage.cost.amount", true));
        }

        @ParameterizedTest(name = "reported cost via {0} is accepted, stored and not replaced")
        @MethodSource
        @DisplayName("test reported OTel cost with currency is accepted, stored in metadata and not replaced")
        void testReportedCostWithCurrencyIsAcceptedAndStored(String testName, String costAttribute,
                boolean withSource) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var currency = RandomStringUtils.secure().nextAlphabetic(3).toUpperCase();
            var source = RandomStringUtils.secure().nextAlphabetic(10);
            var inputTokens = RandomUtils.secure().randomInt(100, 10_000);
            var outputTokens = RandomUtils.secure().randomInt(100, 10_000);
            // Far above the computed price of any of these token counts, so a replaced cost cannot match.
            var reportedCost = BigDecimal.valueOf(RandomUtils.secure().randomLong(1_000_000, 10_000_000), 6);

            var otelSpanBuilder = Span.newBuilder()
                    .setName("llm call")
                    .setTraceId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("gen_ai.system", "openai"))
                    .addAttributes(stringAttribute("gen_ai.request.model", "gpt-4o"))
                    .addAttributes(intAttribute("gen_ai.usage.input_tokens", inputTokens))
                    .addAttributes(intAttribute("gen_ai.usage.output_tokens", outputTokens))
                    .addAttributes(KeyValue.newBuilder().setKey(costAttribute)
                            .setValue(AnyValue.newBuilder().setDoubleValue(reportedCost.doubleValue())).build())
                    .addAttributes(stringAttribute("gen_ai.usage.cost.currency", currency));
            var expectedMetadata = new java.util.LinkedHashMap<String, String>();
            expectedMetadata.put("provider", "openai");
            expectedMetadata.put("gen_ai.usage.cost.currency", currency);
            if (withSource) {
                otelSpanBuilder.addAttributes(stringAttribute("gen_ai.usage.cost.source", source));
                expectedMetadata.put("gen_ai.usage.cost.source", source);
            }
            var otelSpan = otelSpanBuilder.build();

            sendProtobufTraces(List.of(otelSpan), "Test Project", workspaceName, okApikey, true, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = OpenTelemetryMapper
                    .toOpikSpan(otelSpan, OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceId, null)
                    .toBuilder()
                    .usage(Map.of("prompt_tokens", inputTokens, "completion_tokens", outputTokens,
                            "total_tokens", inputTokens + outputTokens))
                    .metadata(withOtelIds(JsonUtils.valueToTree(expectedMetadata), otelSpan))
                    .environment("")
                    .build();

            var spans = spanResourceClient.getByTraceIdAndProject(opikTraceId, "Test Project", workspaceName,
                    okApikey);
            assertThat(spans.content()).hasSize(1);
            var persistedSpan = spans.content().getFirst();
            assertThat(persistedSpan)
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(expectedSpan);
            assertThat(persistedSpan.totalEstimatedCost()).isEqualByComparingTo(reportedCost);
        }

        Stream<Arguments> semconvCacheAndReasoningTokensArePricedOnce() {
            // Prices per token from the built-in price file. Each counts the cache inside the input tokens and the
            // reasoning inside the output tokens, as the semantic conventions define them.
            var sonnetInput = new BigDecimal("3e-6");
            var sonnetCacheRead = new BigDecimal("3e-7");
            var sonnetCacheWrite = new BigDecimal("3.75e-6");
            var sonnetOutput = new BigDecimal("1.5e-5");
            CostFormula sonnetCost = (input, cacheRead, cacheWrite, output, reasoning) -> sonnetInput
                    .multiply(BigDecimal.valueOf(input - cacheRead - cacheWrite))
                    .add(sonnetCacheRead.multiply(BigDecimal.valueOf(cacheRead)))
                    .add(sonnetCacheWrite.multiply(BigDecimal.valueOf(cacheWrite)))
                    .add(sonnetOutput.multiply(BigDecimal.valueOf(output)));
            var cacheCreationKey = "gen_ai.usage.cache_creation.input_tokens";
            // The name the GenAI semantic conventions use since their v0.1.0 release.
            var cacheWriteKey = "gen_ai.usage.cache_write.input_tokens";
            return Stream.of(
                    arguments("anthropic", "claude-sonnet-4-5", "anthropic", true, cacheCreationKey,
                            "cache_creation.input_tokens", sonnetCost),
                    arguments("anthropic", "claude-sonnet-4-5", "anthropic", true, cacheWriteKey,
                            "cache_write.input_tokens", sonnetCost),
                    arguments("aws.bedrock", "anthropic.claude-3-5-sonnet-20241022-v2:0", "bedrock", true,
                            cacheCreationKey, "cache_creation.input_tokens", sonnetCost),
                    arguments("aws.bedrock", "anthropic.claude-3-5-sonnet-20241022-v2:0", "bedrock", true,
                            cacheWriteKey, "cache_write.input_tokens", sonnetCost),
                    // No cache-write or reasoning price: written tokens bill as input, reasoning as output.
                    arguments("openai", "gpt-4o", "openai", true, cacheCreationKey, "cache_creation.input_tokens",
                            (CostFormula) (input, cacheRead, cacheWrite, output, reasoning) -> new BigDecimal("2.5e-6")
                                    .multiply(BigDecimal.valueOf(input - cacheRead))
                                    .add(new BigDecimal("1.25e-6").multiply(BigDecimal.valueOf(cacheRead)))
                                    .add(new BigDecimal("1e-5").multiply(BigDecimal.valueOf(output)))),
                    // Reasoning has a price of its own, below the output one.
                    arguments("perplexity", "perplexity/sonar-deep-research", "perplexity", false, null, null,
                            (CostFormula) (input, cacheRead, cacheWrite, output, reasoning) -> new BigDecimal("2e-6")
                                    .multiply(BigDecimal.valueOf(input))
                                    .add(new BigDecimal("8e-6").multiply(BigDecimal.valueOf(output - reasoning)))
                                    .add(new BigDecimal("3e-6").multiply(BigDecimal.valueOf(reasoning)))));
        }

        @FunctionalInterface
        interface CostFormula {
            BigDecimal cost(int input, int cacheRead, int cacheWrite, int output, int reasoning);
        }

        @ParameterizedTest(name = "{0} {1} {4}")
        @MethodSource
        @DisplayName("semconv cache and reasoning tokens, counted inside the input and output tokens, are priced once")
        void semconvCacheAndReasoningTokensArePricedOnce(String reportedProvider, String model,
                String expectedProvider, boolean withCache, String cacheWriteKey, String expectedCacheWriteKey,
                CostFormula expectedCost) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var cacheRead = withCache ? RandomUtils.secure().randomInt(1_000, 5_000) : 0;
            var cacheWrite = withCache ? RandomUtils.secure().randomInt(1_000, 5_000) : 0;
            var input = cacheRead + cacheWrite + RandomUtils.secure().randomInt(1_000, 5_000);
            var reasoning = RandomUtils.secure().randomInt(100, 1_000);
            var output = reasoning + RandomUtils.secure().randomInt(100, 1_000);

            var attributes = new ArrayList<>(List.of(
                    stringAttribute("gen_ai.system", reportedProvider),
                    stringAttribute("gen_ai.request.model", model),
                    intAttribute("gen_ai.usage.input_tokens", input),
                    intAttribute("gen_ai.usage.output_tokens", output),
                    intAttribute("gen_ai.usage.reasoning.output_tokens", reasoning)));
            var expectedUsage = new HashMap<>(Map.of("prompt_tokens", input, "completion_tokens", output,
                    "total_tokens", input + output, "reasoning.output_tokens", reasoning));
            if (withCache) {
                attributes.add(intAttribute("gen_ai.usage.cache_read.input_tokens", cacheRead));
                attributes.add(intAttribute(cacheWriteKey, cacheWrite));
                expectedUsage.put("cache_read.input_tokens", cacheRead);
                expectedUsage.put(expectedCacheWriteKey, cacheWrite);
            }
            var otelSpan = topLevelSpan(attributes);
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(SpanType.llm)
                    .model(model)
                    .provider(expectedProvider)
                    .usage(expectedUsage)
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of("provider", expectedProvider)),
                            otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
            assertThat(actualSpans.getFirst().totalEstimatedCost())
                    .isEqualByComparingTo(expectedCost.cost(input, cacheRead, cacheWrite, output, reasoning));
        }

        /**
         * The semconv per-modality counts. Each input count includes its cache reads, and the aggregates add them up,
         * as the semantic conventions define them.
         */
        record ModalityTokens(int textInput, int textCacheRead, int audioInput, int audioCacheRead, int imageInput,
                int imageCacheRead, int textOutput, int audioOutput, int imageOutput) {

            int input() {
                return textInput + audioInput + imageInput;
            }

            int cacheRead() {
                return textCacheRead + audioCacheRead + imageCacheRead;
            }

            int output() {
                return textOutput + audioOutput + imageOutput;
            }
        }

        @FunctionalInterface
        interface ModalityCostFormula {
            BigDecimal cost(ModalityTokens tokens);
        }

        private static BigDecimal cost(String rate, long tokens) {
            return new BigDecimal(rate).multiply(BigDecimal.valueOf(tokens));
        }

        Stream<Arguments> semconvModalityTokensArePricedAtTheirRates() {
            // Rates from the built-in price file. A modality without a rate of its own bills at the text rate.
            return Stream.of(
                    // Audio and image input, their cache reads and audio output each have a rate; image output doesn't.
                    arguments("openai", "gpt-realtime", "openai", (ModalityCostFormula) tokens -> cost("4e-6",
                            tokens.textInput() - tokens.textCacheRead())
                            .add(cost("3.2e-5", tokens.audioInput() - tokens.audioCacheRead()))
                            .add(cost("5e-6", tokens.imageInput() - tokens.imageCacheRead()))
                            .add(cost("4e-7", tokens.textCacheRead() + tokens.audioCacheRead()))
                            .add(cost("5e-7", tokens.imageCacheRead()))
                            .add(cost("1.6e-5", tokens.textOutput() + tokens.imageOutput()))
                            .add(cost("6.4e-5", tokens.audioOutput()))),
                    // Image input, its cache reads and image output have a rate; text output is free.
                    arguments("openai", "gpt-image-1", "openai", (ModalityCostFormula) tokens -> cost("5e-6",
                            tokens.textInput() - tokens.textCacheRead() + tokens.audioInput()
                                    - tokens.audioCacheRead())
                            .add(cost("1e-5", tokens.imageInput() - tokens.imageCacheRead()))
                            .add(cost("1.25e-6", tokens.textCacheRead() + tokens.audioCacheRead()))
                            .add(cost("2.5e-6", tokens.imageCacheRead()))
                            .add(cost("4e-5", tokens.imageOutput()))),
                    // Audio input and its cache reads have a rate.
                    arguments("gcp.gemini", "gemini-2.5-flash", "google_ai", (ModalityCostFormula) tokens -> cost(
                            "3e-7", tokens.textInput() - tokens.textCacheRead() + tokens.imageInput()
                                    - tokens.imageCacheRead())
                            .add(cost("1e-6", tokens.audioInput() - tokens.audioCacheRead()))
                            .add(cost("3e-8", tokens.textCacheRead() + tokens.imageCacheRead()))
                            .add(cost("1e-7", tokens.audioCacheRead()))
                            .add(cost("2.5e-6", tokens.output()))),
                    // Image output has a rate, and so does audio input, but not its cache reads.
                    arguments("gcp.gemini", "gemini-2.5-flash-image", "google_ai", (ModalityCostFormula) tokens -> cost(
                            "3e-7", tokens.textInput() - tokens.textCacheRead() + tokens.imageInput()
                                    - tokens.imageCacheRead())
                            .add(cost("1e-6", tokens.audioInput() - tokens.audioCacheRead()))
                            .add(cost("3e-8", tokens.cacheRead()))
                            .add(cost("2.5e-6", tokens.textOutput() + tokens.audioOutput()))
                            .add(cost("3e-5", tokens.imageOutput()))),
                    // Audio input and output have a rate. Without a cache rate, cache reads bill as input.
                    arguments("aws.bedrock", "amazon.nova-2-sonic-v1:0", "bedrock",
                            (ModalityCostFormula) tokens -> cost(
                                    "3.3e-7", tokens.textInput() + tokens.imageInput() + tokens.audioCacheRead())
                                    .add(cost("3e-6", tokens.audioInput() - tokens.audioCacheRead()))
                                    .add(cost("2.75e-6", tokens.textOutput() + tokens.imageOutput()))
                                    .add(cost("1.2e-5", tokens.audioOutput()))),
                    // No modality rates: every modality bills at the text rates.
                    arguments("anthropic", "claude-sonnet-4-5", "anthropic", (ModalityCostFormula) tokens -> cost(
                            "3e-6", tokens.input() - tokens.cacheRead())
                            .add(cost("3e-7", tokens.cacheRead()))
                            .add(cost("1.5e-5", tokens.output()))));
        }

        @ParameterizedTest(name = "{0} {1}")
        @MethodSource
        @DisplayName("semconv per-modality tokens, counted inside the input and output tokens, are priced at their rates")
        void semconvModalityTokensArePricedAtTheirRates(String reportedProvider, String model,
                String expectedProvider, ModalityCostFormula expectedCost) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var textCacheRead = RandomUtils.secure().randomInt(100, 1_000);
            var audioCacheRead = RandomUtils.secure().randomInt(100, 1_000);
            var imageCacheRead = RandomUtils.secure().randomInt(100, 1_000);
            var tokens = new ModalityTokens(textCacheRead + RandomUtils.secure().randomInt(1_000, 5_000),
                    textCacheRead, audioCacheRead + RandomUtils.secure().randomInt(1_000, 5_000), audioCacheRead,
                    imageCacheRead + RandomUtils.secure().randomInt(1_000, 5_000), imageCacheRead,
                    RandomUtils.secure().randomInt(100, 1_000), RandomUtils.secure().randomInt(100, 1_000),
                    RandomUtils.secure().randomInt(100, 1_000));

            var otelSpan = topLevelSpan(List.of(
                    stringAttribute("gen_ai.system", reportedProvider),
                    stringAttribute("gen_ai.request.model", model),
                    intAttribute("gen_ai.usage.input_tokens", tokens.input()),
                    intAttribute("gen_ai.usage.output_tokens", tokens.output()),
                    intAttribute("gen_ai.usage.cache_read.input_tokens", tokens.cacheRead()),
                    intAttribute("gen_ai.usage.text.input_tokens", tokens.textInput()),
                    intAttribute("gen_ai.usage.text.cache_read.input_tokens", tokens.textCacheRead()),
                    intAttribute("gen_ai.usage.audio.input_tokens", tokens.audioInput()),
                    intAttribute("gen_ai.usage.audio.cache_read.input_tokens", tokens.audioCacheRead()),
                    intAttribute("gen_ai.usage.image.input_tokens", tokens.imageInput()),
                    intAttribute("gen_ai.usage.image.cache_read.input_tokens", tokens.imageCacheRead()),
                    intAttribute("gen_ai.usage.text.output_tokens", tokens.textOutput()),
                    intAttribute("gen_ai.usage.audio.output_tokens", tokens.audioOutput()),
                    intAttribute("gen_ai.usage.image.output_tokens", tokens.imageOutput())));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedUsage = new HashMap<String, Integer>();
            expectedUsage.put("prompt_tokens", tokens.input());
            expectedUsage.put("completion_tokens", tokens.output());
            expectedUsage.put("total_tokens", tokens.input() + tokens.output());
            expectedUsage.put("cache_read.input_tokens", tokens.cacheRead());
            expectedUsage.put("text.input_tokens", tokens.textInput());
            expectedUsage.put("text.cache_read.input_tokens", tokens.textCacheRead());
            expectedUsage.put("audio.input_tokens", tokens.audioInput());
            expectedUsage.put("audio.cache_read.input_tokens", tokens.audioCacheRead());
            expectedUsage.put("image.input_tokens", tokens.imageInput());
            expectedUsage.put("image.cache_read.input_tokens", tokens.imageCacheRead());
            expectedUsage.put("text.output_tokens", tokens.textOutput());
            expectedUsage.put("audio.output_tokens", tokens.audioOutput());
            expectedUsage.put("image.output_tokens", tokens.imageOutput());
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(SpanType.llm)
                    .model(model)
                    .provider(expectedProvider)
                    .usage(expectedUsage)
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of("provider", expectedProvider)),
                            otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
            assertThat(actualSpans.getFirst().totalEstimatedCost())
                    .isEqualByComparingTo(expectedCost.cost(tokens));
        }

        private KeyValue stringAttribute(String key, String value) {
            return KeyValue.newBuilder().setKey(key)
                    .setValue(AnyValue.newBuilder().setStringValue(value)).build();
        }

        private KeyValue intAttribute(String key, long value) {
            return KeyValue.newBuilder().setKey(key)
                    .setValue(AnyValue.newBuilder().setIntValue(value)).build();
        }

        @Test
        @DisplayName("test thread_id support in OpenTelemetry")
        void testThreadIdSupport() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();
            String threadId = "test-thread-123";

            // Create a root span with thread_id attribute
            var rootSpan = Span.newBuilder()
                    .setName("root span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("thread_id")
                            .setValue(AnyValue.newBuilder().setStringValue(threadId))
                            .build())
                    .build();

            // Create a child span
            var childSpan = Span.newBuilder()
                    .setName("child span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(rootSpan, childSpan);

            // Calculate expected Opik trace ID
            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            // Send the spans
            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            // Verify the trace was created with the correct thread_id
            Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, okApikey);
            assertThat(trace.id()).isEqualTo(expectedOpikTraceId);
            assertThat(trace.threadId()).isEqualTo(threadId);

            // Verify the spans were created
            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            // Verify the root span has thread_id in metadata
            var rootSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(rootSpanFromDb.metadata().get("thread_id").asText()).isEqualTo(threadId);
        }

        @Test
        @DisplayName("input and output attributes holding chat messages land at the top level, with the thread id")
        void inputAndOutputMessageAttributesLandAtTheTopLevel() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var threadId = RandomStringUtils.secure().nextAlphanumeric(20);
            // The shape a client logs around an OpenAI-compatible call, such as one to OpenRouter
            var input = JsonUtils.createObjectNode();
            input.putArray("messages")
                    .add(JsonUtils.createObjectNode().put("role", "system")
                            .put("content", RandomStringUtils.secure().nextAlphanumeric(20)))
                    .add(JsonUtils.createObjectNode().put("role", "user")
                            .put("content", RandomStringUtils.secure().nextAlphanumeric(20)));
            var output = JsonUtils.createObjectNode();
            output.putArray("messages")
                    .add(JsonUtils.createObjectNode().put("role", "assistant")
                            .put("content", RandomStringUtils.secure().nextAlphanumeric(40)));

            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            var startTime = Instant.ofEpochMilli(System.currentTimeMillis() - 1_000);
            var endTime = startTime.plusMillis(500);
            var otelSpanId = RandomUtils.insecure().randomBytes(8);
            var root = Span.newBuilder()
                    .setName(name)
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(otelSpanId))
                    .setStartTimeUnixNano(startTime.toEpochMilli() * 1_000_000L)
                    .setEndTimeUnixNano(endTime.toEpochMilli() * 1_000_000L)
                    .addAttributes(attribute("input", input.toString()))
                    .addAttributes(attribute("output", output.toString()))
                    .addAttributes(attribute("thread_id", threadId))
                    .build();
            sendProtobufTraces(List.of(root), projectName, workspaceName, okApikey, true, null);

            var opikTraceId = opikTraceIdOf(root);
            var metadata = JsonUtils.createObjectNode().put("thread_id", threadId);
            var expectedSpan = com.comet.opik.api.Span.builder()
                    .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpanId, startTime.toEpochMilli()))
                    .traceId(opikTraceId)
                    .name(name)
                    .type(SpanType.general)
                    .source(Source.SDK)
                    .startTime(startTime)
                    .endTime(endTime)
                    .input(input)
                    .output(output)
                    .metadata(withOtelIds(metadata, root))
                    .environment("")
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan));

            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(name)
                    .startTime(startTime)
                    .endTime(endTime)
                    .input(input)
                    .output(output)
                    .metadata(withOtelTraceId(metadata, root))
                    .threadId(threadId)
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();
            // The shared ignore list skips threadId, which this test is about
            var ignoredTraceFields = Arrays.stream(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .filter(field -> !"threadId".equals(field))
                    .toArray(String[]::new);
            assertThat(traceResourceClient.getById(opikTraceId, workspaceName, okApikey))
                    .usingRecursiveComparison()
                    .ignoringFields(ignoredTraceFields)
                    .isEqualTo(expectedTrace);
        }

        @Test
        @DisplayName("test gen_ai.conversation.id maps to threadId in OpenTelemetry")
        void testGenAiConversationIdSupport() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();
            String conversationId = "conversation-456";

            // Create a root span with gen_ai.conversation.id attribute
            var rootSpan = Span.newBuilder()
                    .setName("root span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.conversation.id")
                            .setValue(AnyValue.newBuilder().setStringValue(conversationId))
                            .build())
                    .build();

            // Create a child span
            var childSpan = Span.newBuilder()
                    .setName("child span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(rootSpan, childSpan);

            // Calculate expected Opik trace ID
            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            // Send the spans
            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            // Verify the trace was created with gen_ai.conversation.id mapped to threadId
            Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, okApikey);
            assertThat(trace.id()).isEqualTo(expectedOpikTraceId);
            assertThat(trace.threadId()).isEqualTo(conversationId);

            // Verify the spans were created
            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            // Verify the root span has thread_id in metadata (mapped from gen_ai.conversation.id)
            var rootSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(rootSpanFromDb.metadata().get("thread_id").asText()).isEqualTo(conversationId);
        }

        @Test
        @DisplayName("test integer thread_id is properly stored in OpenTelemetry traces")
        void testIntegerThreadIdSupport() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();
            long integerThreadId = 98765L;

            // Create a root span with thread_id as integer (per OpenTelemetry thread.id spec)
            var rootSpan = Span.newBuilder()
                    .setName("root span with int thread_id")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("thread_id")
                            .setValue(AnyValue.newBuilder().setIntValue(integerThreadId))
                            .build())
                    .build();

            // Create a child span
            var childSpan = Span.newBuilder()
                    .setName("child span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(rootSpan, childSpan);

            // Calculate expected Opik trace ID
            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            // Send the spans
            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            // Verify the trace was created with integer thread_id converted to string
            Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, okApikey);
            assertThat(trace.id()).isEqualTo(expectedOpikTraceId);
            assertThat(trace.threadId()).isEqualTo(String.valueOf(integerThreadId));

            // Verify the spans were created
            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            // Verify the root span has thread_id in metadata as integer
            var rootSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(rootSpanFromDb.metadata().get("thread_id").asLong()).isEqualTo(integerThreadId);
        }

        @Test
        @DisplayName("opik.thread_tags on the root span of a new trace tags its thread, and only there")
        void rootSpanThreadTagsTagItsThread() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String threadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String tagA = RandomStringUtils.secure().nextAlphanumeric(10);
            String tagB = RandomStringUtils.secure().nextAlphanumeric(10);
            long startMillis = System.currentTimeMillis() - 10_000;

            var threadTrace = threadTraceSpans(threadId, startMillis,
                    stringAttribute("opik.thread_tags", "[\"" + tagA + "\", \"" + tagB + "\"]"),
                    stringAttribute("opik.thread_tags", RandomStringUtils.secure().nextAlphanumeric(10)));
            // Thread tags of a root span without a thread id have no thread to tag
            var traceWithoutThread = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano(startMillis * 1_000_000L)
                    .setEndTimeUnixNano((startMillis + 100) * 1_000_000L)
                    .addAttributes(stringAttribute("opik.thread_tags", RandomStringUtils.secure().nextAlphanumeric(10)))
                    .build();

            sendProtobufTraces(Stream.concat(threadTrace.stream(), Stream.of(traceWithoutThread)).toList(),
                    projectName, workspaceName, okApikey, true, null);

            var trace = traceResourceClient.getById(opikTraceId(threadTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(trace), threadId, Set.of(tagA, tagB), workspaceName, null);
        }

        @Test
        @DisplayName("opik.thread_tags stay on the thread when it registers a later trace, and later tags add to them")
        void threadTagsStayWhenTheThreadRegistersLaterTracesAndLaterTagsAddToThem() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String threadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String tagA = RandomStringUtils.secure().nextAlphanumeric(10);
            String tagB = RandomStringUtils.secure().nextAlphanumeric(10);
            String tagC = RandomStringUtils.secure().nextAlphanumeric(10);
            long startMillis = System.currentTimeMillis() - 10_000;

            var firstTrace = threadTraceSpans(threadId, startMillis,
                    stringAttribute("opik.thread_tags", tagA + "," + tagB), null);
            sendProtobufTraces(firstTrace, projectName, workspaceName, okApikey, true, null);
            var first = traceResourceClient.getById(opikTraceId(firstTrace), workspaceName, okApikey);
            var tagged = assertThreadEventually(List.of(first), threadId, Set.of(tagA, tagB), workspaceName, null);

            // The thread registration of a trace without thread tags rewrites the thread row: it keeps the tags
            var untaggedTrace = threadTraceSpans(threadId, startMillis + 1_000, null, null);
            sendProtobufTraces(untaggedTrace, projectName, workspaceName, okApikey, true, null);
            var untagged = traceResourceClient.getById(opikTraceId(untaggedTrace), workspaceName, okApikey);
            var registered = assertThreadEventually(List.of(first, untagged), threadId, Set.of(tagA, tagB),
                    workspaceName, tagged.lastUpdatedAt());

            var secondTrace = threadTraceSpans(threadId, startMillis + 2_000,
                    stringArrayAttribute("opik.thread_tags", tagB, tagC), null);
            sendProtobufTraces(secondTrace, projectName, workspaceName, okApikey, true, null);
            var second = traceResourceClient.getById(opikTraceId(secondTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(first, untagged, second), threadId, Set.of(tagA, tagB, tagC),
                    workspaceName, registered.lastUpdatedAt());
        }

        @Test
        @DisplayName("opik.thread_tags tag only their own thread when root spans of two traces get the same Opik id")
        void threadTagsTagOnlyTheirOwnThreadWhenRootSpanIdsCollide() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String firstThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String secondThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String firstTag = RandomStringUtils.secure().nextAlphanumeric(10);
            String secondTag = RandomStringUtils.secure().nextAlphanumeric(10);
            long startMillis = System.currentTimeMillis() - 10_000;
            // The Opik span id derives from the OTel span id and the trace's millisecond: these roots share it
            var rootSpanId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());

            var firstTrace = threadTraceSpans(firstThreadId, rootSpanId, startMillis,
                    stringAttribute("opik.thread_tags", firstTag), null);
            var secondTrace = threadTraceSpans(secondThreadId, rootSpanId, startMillis,
                    stringAttribute("opik.thread_tags", secondTag), null);
            sendProtobufTraces(Stream.concat(firstTrace.stream(), secondTrace.stream()).toList(), projectName,
                    workspaceName, okApikey, true, null);

            var first = traceResourceClient.getById(opikTraceId(firstTrace), workspaceName, okApikey);
            var second = traceResourceClient.getById(opikTraceId(secondTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(first), firstThreadId, Set.of(firstTag), workspaceName, null);
            assertThreadEventually(List.of(second), secondThreadId, Set.of(secondTag), workspaceName, null);
        }

        @Test
        @DisplayName("opik.thread_tags on a later top-level span of a stored trace add no tags, whichever thread it names")
        void threadTagsOfAStoredTraceAddNoTags() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String threadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String otherThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String tag = RandomStringUtils.secure().nextAlphanumeric(10);
            long startMillis = System.currentTimeMillis() - 10_000;

            var storedTrace = threadTraceSpans(threadId, startMillis, stringAttribute("opik.thread_tags", tag), null);
            sendProtobufTraces(storedTrace, projectName, workspaceName, okApikey, true, null);
            var stored = traceResourceClient.getById(opikTraceId(storedTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(stored), threadId, Set.of(tag), workspaceName, null);

            // Only the thread registration of a new trace adds its tags, and a stored trace is not registered again
            var otelTraceId = storedTrace.getFirst().getTraceId();
            for (var namedThreadId : List.of(otherThreadId, threadId)) {
                sendProtobufTraces(List.of(topLevelSpan(otelTraceId, namedThreadId, startMillis + 600,
                        stringAttribute("opik.thread_tags", RandomStringUtils.secure().nextAlphanumeric(10)))),
                        projectName, workspaceName, okApikey, true, null);
            }

            assertThat(traceResourceClient.getTraceThreadResponse(otherThreadId, stored.projectId(), okApikey,
                    workspaceName).getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            assertThreadEventually(List.of(stored), threadId, Set.of(tag), workspaceName, null);
        }

        @Test
        @DisplayName("opik.thread_tags tag a thread with room even when a thread getting the same tags is full")
        void threadTagsTagAThreadWithRoomWhenAThreadGettingTheSameTagsIsFull() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String fullThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String threadWithRoomId = RandomStringUtils.secure().nextAlphanumeric(20);
            String newTag = RandomStringUtils.secure().nextAlphanumeric(10);
            var fullTags = randomTags(TagOperations.MAX_TAGS_PER_ITEM);
            long startMillis = System.currentTimeMillis() - 10_000;

            var fullTrace = threadTraceSpans(fullThreadId, startMillis,
                    stringArrayAttribute("opik.thread_tags", fullTags), null);
            sendProtobufTraces(fullTrace, projectName, workspaceName, okApikey, true, null);
            var full = traceResourceClient.getById(opikTraceId(fullTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(full), fullThreadId, Set.of(fullTags), workspaceName, null);

            var laterFullTrace = threadTraceSpans(fullThreadId, startMillis + 1_000,
                    stringAttribute("opik.thread_tags", newTag), null);
            var withRoomTrace = threadTraceSpans(threadWithRoomId, startMillis + 1_000,
                    stringAttribute("opik.thread_tags", newTag), null);
            sendProtobufTraces(Stream.concat(laterFullTrace.stream(), withRoomTrace.stream()).toList(), projectName,
                    workspaceName, okApikey, true, null);

            var laterFull = traceResourceClient.getById(opikTraceId(laterFullTrace), workspaceName, okApikey);
            var withRoom = traceResourceClient.getById(opikTraceId(withRoomTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(withRoom), threadWithRoomId, Set.of(newTag), workspaceName, null);
            assertThreadEventually(List.of(full, laterFull), fullThreadId, Set.of(fullTags), workspaceName, null);
        }

        @Test
        @DisplayName("opik.thread_tags over the limit, in one span or across the traces of a thread, leave the thread untagged")
        void threadTagsOverTheLimitLeaveTheThreadUntagged() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            String projectName = RandomStringUtils.secure().nextAlphanumeric(20);
            String spanThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            String tracesThreadId = RandomStringUtils.secure().nextAlphanumeric(20);
            long startMillis = System.currentTimeMillis() - 10_000;

            var overLimitSpanTrace = threadTraceSpans(spanThreadId, startMillis,
                    stringArrayAttribute("opik.thread_tags", randomTags(TagOperations.MAX_TAGS_PER_ITEM + 10)), null);
            var halfTrace = threadTraceSpans(tracesThreadId, startMillis,
                    stringArrayAttribute("opik.thread_tags", randomTags(TagOperations.MAX_TAGS_PER_ITEM / 2 + 1)),
                    null);
            var otherHalfTrace = threadTraceSpans(tracesThreadId, startMillis + 1_000,
                    stringArrayAttribute("opik.thread_tags", randomTags(TagOperations.MAX_TAGS_PER_ITEM / 2 + 1)),
                    null);
            sendProtobufTraces(Stream.of(overLimitSpanTrace, halfTrace, otherHalfTrace).flatMap(List::stream).toList(),
                    projectName, workspaceName, okApikey, true, null);

            var overLimitSpan = traceResourceClient.getById(opikTraceId(overLimitSpanTrace), workspaceName, okApikey);
            var half = traceResourceClient.getById(opikTraceId(halfTrace), workspaceName, okApikey);
            var otherHalf = traceResourceClient.getById(opikTraceId(otherHalfTrace), workspaceName, okApikey);
            assertThreadEventually(List.of(overLimitSpan), spanThreadId, null, workspaceName, null);
            assertThreadEventually(List.of(half, otherHalf), tracesThreadId, null, workspaceName, null);
        }

        private String[] randomTags(int count) {
            return Stream.generate(() -> RandomStringUtils.secure().nextAlphanumeric(10))
                    .limit(count)
                    .toArray(String[]::new);
        }

        /** A top-level span of the given OTel trace, in the given thread, carrying the given thread tags. */
        private Span topLevelSpan(ByteString otelTraceId, String threadId, long startMillis, KeyValue threadTags) {
            return Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(otelTraceId)
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano(startMillis * 1_000_000L)
                    .setEndTimeUnixNano((startMillis + 100) * 1_000_000L)
                    .addAttributes(stringAttribute("thread_id", threadId))
                    .addAttributes(threadTags)
                    .build();
        }

        /**
         * A root span in the thread, carrying the given thread tags attribute, and a child span carrying the given
         * child attribute, if any.
         */
        private List<Span> threadTraceSpans(String threadId, long startMillis, KeyValue rootThreadTags,
                KeyValue childAttribute) {
            return threadTraceSpans(threadId, ByteString.copyFrom(UUID.randomUUID().toString().getBytes()),
                    startMillis, rootThreadTags, childAttribute);
        }

        private List<Span> threadTraceSpans(String threadId, ByteString rootSpanId, long startMillis,
                KeyValue rootThreadTags, KeyValue childAttribute) {
            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            var rootSpan = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(otelTraceId)
                    .setSpanId(rootSpanId)
                    .setStartTimeUnixNano(startMillis * 1_000_000L)
                    .setEndTimeUnixNano((startMillis + 500) * 1_000_000L)
                    .addAttributes(stringAttribute("thread_id", threadId))
                    .addAttributes(stringAttribute("input", RandomStringUtils.secure().nextAlphanumeric(10)))
                    .addAttributes(stringAttribute("output", RandomStringUtils.secure().nextAlphanumeric(10)));
            if (rootThreadTags != null) {
                rootSpan.addAttributes(rootThreadTags);
            }
            var childSpan = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(otelTraceId)
                    .setParentSpanId(rootSpanId)
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((startMillis + 100) * 1_000_000L)
                    .setEndTimeUnixNano((startMillis + 400) * 1_000_000L);
            if (childAttribute != null) {
                childSpan.addAttributes(childAttribute);
            }
            return List.of(rootSpan.build(), childSpan.build());
        }

        private UUID opikTraceId(List<Span> otelSpans) {
            var minTimestampMs = Duration.ofNanos(otelSpans.stream()
                    .map(Span::getStartTimeUnixNano)
                    .min(Long::compareTo)
                    .orElseThrow()).toMillis();
            return OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpans.getFirst().getTraceId().toByteArray(),
                    minTimestampMs);
        }

        private KeyValue stringArrayAttribute(String key, String... values) {
            var array = ArrayValue.newBuilder();
            Stream.of(values).forEach(value -> array.addValues(AnyValue.newBuilder().setStringValue(value)));
            return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setArrayValue(array)).build();
        }

        /**
         * Waits until the threads API returns the thread of the given traces with the given tags, and, when given,
         * updated after the given instant. Returns the thread it read.
         */
        private TraceThread assertThreadEventually(List<Trace> traces, String threadId, Set<String> expectedTags,
                String workspaceName, Instant updatedAfter) {
            var firstTrace = traces.stream().min(Comparator.comparing(Trace::startTime)).orElseThrow();
            var lastTrace = traces.stream().max(Comparator.comparing(Trace::endTime)).orElseThrow();
            var expectedThread = TraceThread.builder()
                    .id(threadId)
                    .projectId(firstTrace.projectId())
                    .startTime(firstTrace.startTime())
                    .endTime(lastTrace.endTime())
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(firstTrace.startTime(),
                            lastTrace.endTime()))
                    .firstMessage(firstTrace.input())
                    .lastMessage(lastTrace.output())
                    .numberOfMessages(traces.size() * 2L)
                    .status(TraceThreadStatus.ACTIVE)
                    .tags(expectedTags)
                    .environment(firstTrace.environment())
                    .build();

            var actualThread = new AtomicReference<TraceThread>();
            Awaitility.await()
                    .atMost(10, TimeUnit.SECONDS)
                    .pollInterval(100, TimeUnit.MILLISECONDS)
                    .untilAsserted(() -> {
                        var thread = traceResourceClient.getTraceThread(threadId, firstTrace.projectId(), okApikey,
                                workspaceName);
                        if (updatedAfter != null) {
                            assertThat(thread.lastUpdatedAt()).isAfter(updatedAfter);
                        }
                        TraceAssertions.assertThreads(List.of(expectedThread), List.of(thread));
                        actualThread.set(thread);
                    });
            return actualThread.get();
        }

        @Test
        @DisplayName("test opik.tags on root span propagates to trace in OpenTelemetry")
        void testRootSpanTagsPropagateToTrace() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();

            // Create a root span with opik.tags attribute
            var rootSpan = Span.newBuilder()
                    .setName("root span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.tags")
                            .setValue(AnyValue.newBuilder()
                                    .setStringValue("[\"machine-learning\", \"nlp\", \"chatbot\"]"))
                            .build())
                    .build();

            // Create a child span
            var childSpan = Span.newBuilder()
                    .setName("child span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(rootSpan, childSpan);

            // Calculate expected Opik trace ID
            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            // Send the spans
            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            // Verify the tags propagated from the root span to the trace
            Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, okApikey);
            assertThat(trace.id()).isEqualTo(expectedOpikTraceId);
            assertThat(trace.tags()).containsExactlyInAnyOrder("machine-learning", "nlp", "chatbot");

            // Verify the root span retains its tags too
            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            var rootSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(rootSpanFromDb.tags()).containsExactlyInAnyOrder("machine-learning", "nlp", "chatbot");
        }

        @Test
        @DisplayName("test token deduplication when parent and child both have usage (PydanticAI/Logfire pattern)")
        void testTokenDeduplicationWhenParentAndChildBothHaveUsage() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();

            // Parent (agent) span with cumulative usage - this simulates PydanticAI/Logfire pattern
            // where the agent span holds the sum of all child LLM calls' tokens
            var parentSpan = Span.newBuilder()
                    .setName("agent span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 2_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(200))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(100))
                            .build())
                    .build();

            // Child LLM span with its own usage - should be preserved after deduplication
            var childSpan = Span.newBuilder()
                    .setName("llm call")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(200))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(100))
                            .build())
                    .build();

            var otelSpans = List.of(parentSpan, childSpan);

            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            // Parent span should have its usage cleared (deduplication)
            var parentSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(parentSpanFromDb.usage()).isNullOrEmpty();

            // Child LLM span should retain its usage (source of truth)
            var childSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() != null)
                    .findFirst()
                    .orElseThrow();
            assertThat(childSpanFromDb.usage()).isNotNull();
            assertThat(childSpanFromDb.usage().get("prompt_tokens")).isEqualTo(200);
            assertThat(childSpanFromDb.usage().get("completion_tokens")).isEqualTo(100);
        }

        @Test
        @DisplayName("test no token deduplication when only parent has usage (no child usage)")
        void testNoTokenDeduplicationWhenOnlyParentHasUsage() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();

            // Parent span with usage; child has no usage - should NOT be deduplicated
            var parentSpan = Span.newBuilder()
                    .setName("llm span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 2_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(150))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(75))
                            .build())
                    .build();

            // Child span with no usage
            var childSpan = Span.newBuilder()
                    .setName("tool call")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(parentSpan, childSpan);

            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            // Parent span should retain its usage because no child spans have usage
            var parentSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(parentSpanFromDb.usage()).isNotNull();
            assertThat(parentSpanFromDb.usage().get("prompt_tokens")).isEqualTo(150);
            assertThat(parentSpanFromDb.usage().get("completion_tokens")).isEqualTo(75);

            // Child span has no usage
            var childSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() != null)
                    .findFirst()
                    .orElseThrow();
            assertThat(childSpanFromDb.usage()).isNullOrEmpty();
        }

        @Test
        @DisplayName("test token deduplication with multiple children having usage")
        void testTokenDeduplicationWithMultipleChildrenHavingUsage() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var parentSpanId = UUID.randomUUID().toString().getBytes();

            // Parent (agent) span with cumulative usage representing the sum of both child calls
            var parentSpan = Span.newBuilder()
                    .setName("agent span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(parentSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 3_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(300))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(150))
                            .build())
                    .build();

            // First child LLM span
            var childSpan1 = Span.newBuilder()
                    .setName("llm call 1")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 2_000) * 1_000_000L)
                    .setEndTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(100))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(50))
                            .build())
                    .build();

            // Second child LLM span
            var childSpan2 = Span.newBuilder()
                    .setName("llm call 2")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setParentSpanId(ByteString.copyFrom(parentSpanId))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.input_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(200))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.usage.output_tokens")
                            .setValue(AnyValue.newBuilder().setIntValue(100))
                            .build())
                    .build();

            var otelSpans = List.of(parentSpan, childSpan1, childSpan2);

            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(3);

            // Parent (agent) span usage must be cleared to avoid double-counting
            var parentSpanFromDb = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .findFirst()
                    .orElseThrow();
            assertThat(parentSpanFromDb.usage()).isNullOrEmpty();

            // Both child LLM spans should retain their individual usage figures
            var childSpans = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() != null)
                    .toList();
            assertThat(childSpans).hasSize(2);
            childSpans.forEach(span -> assertThat(span.usage()).isNotNull());
        }

        @Test
        @DisplayName("test opik.trace_id connects OTEL span to existing OPIK trace without creating a new trace")
        void testOpikTraceIdConnectsToExistingTrace() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            String projectName = "Test Project " + UUID.randomUUID();

            // First, create an existing OPIK trace via the Trace API (must be UUIDv7)
            var existingTraceId = UUID_V7_GENERATOR.generate();
            var existingTrace = Trace.builder()
                    .id(existingTraceId)
                    .name("existing trace")
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build();
            traceResourceClient.createTrace(existingTrace, okApikey, workspaceName);

            // Now send an OTEL span with opik.trace_id pointing to the existing trace
            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var otelSpanId = UUID.randomUUID().toString().getBytes();

            var otelSpan = Span.newBuilder()
                    .setName("attached otel span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(otelSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.trace_id")
                            .setValue(AnyValue.newBuilder().setStringValue(existingTraceId.toString()))
                            .build())
                    .build();

            sendProtobufTraces(List.of(otelSpan), projectName, workspaceName, okApikey, true, null);

            // Verify the span is connected to the existing trace
            var spanPage = spanResourceClient.getByTraceIdAndProject(existingTraceId,
                    projectName, workspaceName, okApikey);
            assertThat(spanPage.size()).isEqualTo(1);

            var attachedSpan = spanPage.content().getFirst();
            assertThat(attachedSpan.traceId()).isEqualTo(existingTraceId);
            assertThat(attachedSpan.parentSpanId()).isNull();
            assertThat(attachedSpan.name()).isEqualTo("attached otel span");

            // Verify opik.trace_id is not leaked into span attributes
            if (attachedSpan.input() != null) {
                assertThat(attachedSpan.input().has("opik.trace_id")).isFalse();
            }
            if (attachedSpan.metadata() != null) {
                assertThat(attachedSpan.metadata().has("opik.trace_id")).isFalse();
            }
        }

        @Test
        @DisplayName("test opik.trace_id and opik.parent_span_id connect OTEL span to existing OPIK span")
        void testOpikTraceIdAndParentSpanIdConnectToExistingSpan() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            String projectName = "Test Project " + UUID.randomUUID();

            // Create an existing OPIK trace and span via the APIs (must be UUIDv7)
            var existingTraceId = UUID_V7_GENERATOR.generate();
            var existingTrace = Trace.builder()
                    .id(existingTraceId)
                    .name("existing trace")
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build();
            traceResourceClient.createTrace(existingTrace, okApikey, workspaceName);

            var existingParentSpanId = UUID_V7_GENERATOR.generate();
            var existingSpan = com.comet.opik.api.Span.builder()
                    .id(existingParentSpanId)
                    .traceId(existingTraceId)
                    .name("existing parent span")
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(4)))
                    .build();
            spanResourceClient.createSpan(existingSpan, okApikey, workspaceName);

            // Send OTEL span with both opik.trace_id and opik.parent_span_id
            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var otelSpanId = UUID.randomUUID().toString().getBytes();

            var otelSpan = Span.newBuilder()
                    .setName("child otel span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(otelSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.trace_id")
                            .setValue(AnyValue.newBuilder().setStringValue(existingTraceId.toString()))
                            .build())
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.parent_span_id")
                            .setValue(AnyValue.newBuilder().setStringValue(existingParentSpanId.toString()))
                            .build())
                    .build();

            sendProtobufTraces(List.of(otelSpan), projectName, workspaceName, okApikey, true, null);

            // Verify the span is connected to the existing trace with the correct parent
            var spanPage = spanResourceClient.getByTraceIdAndProject(existingTraceId,
                    projectName, workspaceName, okApikey);

            // Should have 2 spans: the existing parent and the new child
            assertThat(spanPage.size()).isEqualTo(2);

            var childSpan = spanPage.content().stream()
                    .filter(s -> "child otel span".equals(s.name()))
                    .findFirst()
                    .orElseThrow();
            assertThat(childSpan.traceId()).isEqualTo(existingTraceId);
            assertThat(childSpan.parentSpanId()).isEqualTo(existingParentSpanId);

            // Verify opik attributes are not leaked
            if (childSpan.input() != null) {
                assertThat(childSpan.input().has("opik.trace_id")).isFalse();
                assertThat(childSpan.input().has("opik.parent_span_id")).isFalse();
            }
            if (childSpan.metadata() != null) {
                assertThat(childSpan.metadata().has("opik.trace_id")).isFalse();
                assertThat(childSpan.metadata().has("opik.parent_span_id")).isFalse();
            }
        }

        @Test
        @DisplayName("test mixed batch: spans with and without opik.trace_id override")
        void testMixedBatchWithAndWithoutOpikTraceIdOverride() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            String projectName = "Test Project " + UUID.randomUUID();

            // Create an existing OPIK trace to attach to (must be UUIDv7)
            var existingTraceId = UUID_V7_GENERATOR.generate();
            var existingTrace = Trace.builder()
                    .id(existingTraceId)
                    .name("existing trace")
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build();
            traceResourceClient.createTrace(existingTrace, okApikey, workspaceName);

            // Create a batch with: one normal OTEL root span + one span with opik.trace_id override
            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var normalRootSpanId = UUID.randomUUID().toString().getBytes();
            var overrideSpanId = UUID.randomUUID().toString().getBytes();

            // Normal root span (should create a new trace)
            var normalRootSpan = Span.newBuilder()
                    .setName("normal root span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(normalRootSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            // Span with opik.trace_id override (should attach to existing trace, no new trace)
            var overrideSpan = Span.newBuilder()
                    .setName("override span")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(overrideSpanId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.trace_id")
                            .setValue(AnyValue.newBuilder().setStringValue(existingTraceId.toString()))
                            .build())
                    .build();

            var otelSpans = List.of(normalRootSpan, overrideSpan);

            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedNewTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, projectName, workspaceName, okApikey, true, null);

            // Verify the normal root span created a new trace
            Trace newTrace = traceResourceClient.getById(expectedNewTraceId, workspaceName, okApikey);
            assertThat(newTrace.id()).isEqualTo(expectedNewTraceId);
            assertThat(newTrace.name()).isEqualTo("normal root span");

            // Verify the override span is attached to the existing trace
            var existingTraceSpans = spanResourceClient.getByTraceIdAndProject(existingTraceId,
                    projectName, workspaceName, okApikey);
            assertThat(existingTraceSpans.size()).isEqualTo(1);
            assertThat(existingTraceSpans.content().getFirst().name()).isEqualTo("override span");
            assertThat(existingTraceSpans.content().getFirst().traceId()).isEqualTo(existingTraceId);
        }

        @Test
        @DisplayName("opik.project_name span and resource attributes route each trace to its project, invalid names use the header project")
        void opikProjectNameRoutesTracesToProjects() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var headerProject = "header-project-" + UUID.randomUUID();
            var resourceProject = "resource-project-" + UUID.randomUUID();
            var spanProject = "span-project-" + UUID.randomUUID();

            var resourceRouted = rootAndChild();
            var spanRouted = rootAndChild(projectNameAttribute(spanProject));
            var headerRouted = rootAndChild();
            var tooLongNameRouted = rootAndChild();
            var tooLongSpanNameRouted = rootAndChild(projectNameAttribute("a".repeat(151)));
            var tooLongSpanAndResourceNameRouted = rootAndChild(projectNameAttribute("b".repeat(151)));

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(projectNameAttribute(resourceProject)))
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .addAllSpans(resourceRouted)
                                    .addAllSpans(spanRouted)
                                    .addAllSpans(tooLongSpanNameRouted)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(headerRouted)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(projectNameAttribute("a".repeat(151))))
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .addAllSpans(tooLongNameRouted)
                                    .addAllSpans(tooLongSpanAndResourceNameRouted)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    headerProject, workspaceName, okApikey, HttpStatus.SC_OK, null);

            assertTraceStoredInProject(resourceRouted, resourceProject, workspaceName);
            assertTraceStoredInProject(spanRouted, spanProject, workspaceName);
            assertTraceStoredInProject(headerRouted, headerProject, workspaceName);
            assertTraceStoredInProject(tooLongNameRouted, headerProject, workspaceName);
            assertTraceStoredInProject(tooLongSpanNameRouted, resourceProject, workspaceName);
            assertTraceStoredInProject(tooLongSpanAndResourceNameRouted, headerProject, workspaceName);
        }

        @Test
        @DisplayName("opik.project_name that differs only by accents from an existing project uses that project")
        void opikProjectNameMatchesExistingProjectIgnoringAccents() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var suffix = UUID.randomUUID().toString();
            var existingProject = "cafe-" + suffix;
            var existingProjectRouted = rootAndChild();
            var accentRouted = rootAndChild(projectNameAttribute("café-" + suffix));

            sendBatch(Entity.entity(exportRequest(existingProjectRouted).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", existingProject, workspaceName, okApikey, HttpStatus.SC_OK, null);
            sendBatch(Entity.entity(exportRequest(accentRouted).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", "header-project-" + suffix, workspaceName, okApikey, HttpStatus.SC_OK,
                    null);

            assertTraceStoredInProject(existingProjectRouted, existingProject, workspaceName);
            assertTraceStoredInProject(accentRouted, existingProject, workspaceName);
        }

        @Test
        @DisplayName("opik.project_name accent variants on the spans of one trace store the trace in one project")
        void opikProjectNameAccentVariantsInOneTraceShareOneProject() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var suffix = UUID.randomUUID().toString();
            var spans = rootAndChild();
            var trace = List.of(
                    spans.getFirst().toBuilder().addAttributes(projectNameAttribute("cafe-" + suffix)).build(),
                    spans.getLast().toBuilder().addAttributes(projectNameAttribute("café-" + suffix)).build());

            sendBatch(Entity.entity(exportRequest(trace).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", "header-project-" + suffix, workspaceName, okApikey, HttpStatus.SC_OK,
                    null);

            assertTraceStoredInProject(trace, "cafe-" + suffix, workspaceName);
        }

        @Test
        @DisplayName("opik.project_name on the root span only: the child joins the root's project and trace")
        void opikProjectNameOnRootSpanOnlyKeepsTheChildWithItsRoot() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var headerProject = "header-project-" + UUID.randomUUID();
            var rootProject = "root-project-" + UUID.randomUUID();

            var spans = rootAndChild();
            var root = spans.getFirst().toBuilder().addAttributes(projectNameAttribute(rootProject)).build();
            var child = spans.getLast();
            var grandchild = childOf(child);

            sendBatch(Entity.entity(exportRequest(List.of(root, child, grandchild)).toByteArray(),
                    "application/x-protobuf"), "application/x-protobuf", headerProject, workspaceName, okApikey,
                    HttpStatus.SC_OK, null);

            assertTraceStoredInProject(List.of(root, child, grandchild), rootProject, workspaceName);

            assertThat(traceResourceClient.getTracesByPage(okApikey, workspaceName, rootProject, List.of(),
                    List.of(), 1, 10).content()).extracting(Trace::id).containsExactly(opikTraceIdOf(root));
        }

        @Test
        @DisplayName("opik.project_name on the resource of an ancestor: the child joins the ancestor's project and trace")
        void opikProjectNameOnTheAncestorResourceKeepsTheChildWithItsAncestor() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var resourceProject = "resource-project-" + RandomStringUtils.secure().nextAlphanumeric(20);

            var spans = rootAndChild();
            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder().addAttributes(projectNameAttribute(resourceProject)))
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(spans.getFirst())))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(spans.getLast())))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20), workspaceName, okApikey,
                    HttpStatus.SC_OK, null);

            assertTraceStoredInProject(spans, resourceProject, workspaceName);
        }

        @Test
        @DisplayName("opik.project_name on the resource of a child wins over the project of its ancestor")
        void opikProjectNameOnTheChildResourceWinsOverTheAncestor() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var rootProject = "root-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var resourceProject = "resource-project-" + RandomStringUtils.secure().nextAlphanumeric(20);

            var spans = rootAndChild();
            var root = spans.getFirst().toBuilder().addAttributes(projectNameAttribute(rootProject)).build();
            var child = spans.getLast();
            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(root)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder().addAttributes(projectNameAttribute(resourceProject)))
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(child)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20), workspaceName, okApikey,
                    HttpStatus.SC_OK, null);

            assertTraceStoredInProject(List.of(root), rootProject, workspaceName);
            assertSpansStoredInProject(List.of(child), opikTraceIdOf(child), resourceProject, workspaceName);
        }

        @Test
        @DisplayName("spans without opik.trace_id go into the trace of their ancestor that has it, under their parent")
        void descendantsJoinTheTraceOfTheirAncestorWithOpikTraceId() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var existingTraceId = UUID_V7_GENERATOR.generate();
            traceResourceClient.createTrace(Trace.builder()
                    .id(existingTraceId)
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build(), okApikey, workspaceName);
            var existingSpanId = UUID_V7_GENERATOR.generate();
            spanResourceClient.createSpan(com.comet.opik.api.Span.builder()
                    .id(existingSpanId)
                    .traceId(existingTraceId)
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(4)))
                    .build(), okApikey, workspaceName);

            var parent = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.trace_id", existingTraceId.toString()))
                    .addAttributes(stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()))
                    .addAttributes(stringAttribute("opik.parent_span_id", existingSpanId.toString()))
                    .build();
            var child = childOf(parent);
            var grandchild = childOf(child);

            sendProtobufTraces(List.of(parent, child, grandchild), projectName, workspaceName, okApikey, true, null);

            var mappedTraceId = opikTraceIdOf(parent);
            var expectedParent = expectedSpan(parent, mappedTraceId);
            var expectedChild = expectedSpan(child, mappedTraceId).toBuilder()
                    .traceId(existingTraceId)
                    .parentSpanId(expectedParent.id())
                    .build();
            var expectedGrandchild = expectedSpan(grandchild, mappedTraceId).toBuilder()
                    .traceId(existingTraceId)
                    .parentSpanId(expectedChild.id())
                    .build();

            var storedSpans = spanResourceClient.getByTraceIdAndProject(existingTraceId, projectName,
                    workspaceName, okApikey).content().stream()
                    .filter(span -> !span.id().equals(existingSpanId))
                    .toList();
            assertThat(storedSpans)
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(List.of(expectedParent, expectedChild, expectedGrandchild));
            assertThat(traceResourceClient.getTracesByPage(okApikey, workspaceName, projectName, List.of(),
                    List.of(), 1, 10).content()).extracting(Trace::id).containsExactly(existingTraceId);
        }

        @Test
        @DisplayName("children of a span that takes its id from opik.span_id, without opik.trace_id, stay under it")
        void childrenOfASpanWithOpikSpanIdStayUnderIt() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var parentSpanId = UUID_V7_GENERATOR.generate();
            var parent = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.span_id", parentSpanId.toString()))
                    .build();
            var child = childOf(parent);
            var grandchild = childOf(child);

            sendProtobufTraces(List.of(parent, child, grandchild), projectName, workspaceName, okApikey, true, null);

            var mappedTraceId = opikTraceIdOf(parent);
            var expectedParent = expectedSpan(parent, mappedTraceId);
            var expectedChild = expectedSpan(child, mappedTraceId).toBuilder()
                    .parentSpanId(parentSpanId)
                    .build();
            var expectedGrandchild = expectedSpan(grandchild, mappedTraceId);

            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(List.of(expectedParent, expectedChild, expectedGrandchild));
        }

        @ParameterizedTest(name = "with opik.span_id {0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("a span whose parent id is its own span id is stored as the root span of a new trace")
        void selfParentedSpanIsStoredAsARootSpan(boolean withOpikSpanId) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var otelSpanId = ByteString.copyFrom(RandomUtils.insecure().randomBytes(8));
            var builder = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(otelSpanId)
                    .setParentSpanId(otelSpanId)
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L);
            if (withOpikSpanId) {
                builder.addAttributes(stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()));
            }
            var span = builder.build();

            sendProtobufTraces(List.of(span), projectName, workspaceName, okApikey, true, null);

            var mappedTraceId = opikTraceIdOf(span);
            var expectedSpan = expectedSpan(span, mappedTraceId).toBuilder()
                    .parentSpanId(null)
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan));
            assertThat(traceResourceClient.getTracesByPage(okApikey, workspaceName, projectName, List.of(),
                    List.of(), 1, 10).content()).extracting(Trace::id).containsExactly(mappedTraceId);
        }

        @Test
        @DisplayName("a span attached with opik.trace_id whose opik.parent_span_id is its own opik.span_id is stored as a root span of that trace")
        void attachedSelfParentedSpanIsStoredAsARootSpanOfItsTrace() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var existingTraceId = UUID_V7_GENERATOR.generate();
            traceResourceClient.createTrace(Trace.builder()
                    .id(existingTraceId)
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build(), okApikey, workspaceName);
            var opikSpanId = UUID_V7_GENERATOR.generate().toString();
            var otelSpanId = ByteString.copyFrom(RandomUtils.insecure().randomBytes(8));
            var span = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(otelSpanId)
                    .setParentSpanId(otelSpanId)
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.trace_id", existingTraceId.toString()))
                    .addAttributes(stringAttribute("opik.span_id", opikSpanId))
                    .addAttributes(stringAttribute("opik.parent_span_id", opikSpanId))
                    .build();

            sendProtobufTraces(List.of(span), projectName, workspaceName, okApikey, true, null);

            var expectedSpan = expectedSpan(span, opikTraceIdOf(span)).toBuilder()
                    .traceId(existingTraceId)
                    .parentSpanId(null)
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(existingTraceId, projectName, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan));
        }

        @ParameterizedTest(name = "with opik.span_id {0}")
        @ValueSource(booleans = {false, true})
        @DisplayName("two spans that name each other as parent are stored, each under the other and neither under itself")
        void spansThatNameEachOtherAsParentAreStored(boolean withOpikSpanId) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var otelTraceId = ByteString.copyFrom(RandomUtils.insecure().randomBytes(16));
            var otelSpanIdA = ByteString.copyFrom(RandomUtils.insecure().randomBytes(8));
            var otelSpanIdB = ByteString.copyFrom(RandomUtils.insecure().randomBytes(8));
            var startNanos = (System.currentTimeMillis() - 1_000) * 1_000_000L;
            var spans = Stream.of(Map.entry(otelSpanIdA, otelSpanIdB), Map.entry(otelSpanIdB, otelSpanIdA))
                    .map(ids -> {
                        var builder = Span.newBuilder()
                                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                                .setTraceId(otelTraceId)
                                .setSpanId(ids.getKey())
                                .setParentSpanId(ids.getValue())
                                .setStartTimeUnixNano(startNanos)
                                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L);
                        if (withOpikSpanId) {
                            builder.addAttributes(
                                    stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()));
                        }
                        return builder.build();
                    })
                    .toList();

            sendProtobufTraces(spans, projectName, workspaceName, okApikey, true, null);

            var mappedTraceId = opikTraceIdOf(spans.getFirst());
            var spanA = expectedSpan(spans.getFirst(), mappedTraceId);
            var spanB = expectedSpan(spans.getLast(), mappedTraceId);
            var expectedSpans = List.of(
                    spanA.toBuilder().parentSpanId(spanB.id()).build(),
                    spanB.toBuilder().parentSpanId(spanA.id()).build());
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSpans);
        }

        @Test
        @DisplayName("a child exported before its parent, which joins an existing trace with opik.trace_id, keeps the parent's id")
        void childExportedBeforeItsAttachedParentKeepsTheParentId() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var existingTraceId = UUID_V7_GENERATOR.generate();
            var parent = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.trace_id", existingTraceId.toString()))
                    .build();
            var child = childOf(parent);

            // The child ends first, so it is exported in an earlier request than its parent
            sendProtobufTraces(List.of(child), projectName, workspaceName, okApikey, true, null);
            sendProtobufTraces(List.of(parent), projectName, workspaceName, okApikey, true, null);

            var mappedTraceId = opikTraceIdOf(child);
            var expectedParent = expectedSpan(parent, mappedTraceId);
            var expectedChild = expectedSpan(child, mappedTraceId);
            assertThat(spanResourceClient.getByTraceIdAndProject(existingTraceId, projectName, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedParent));
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedChild.toBuilder().parentSpanId(expectedParent.id()).build()));
        }

        @Test
        @DisplayName("a span between two spans that share an opik.span_id keeps its own parent, so no parent cycle is stored")
        void spanBetweenTwoSpansSharingAnOpikSpanIdKeepsItsOwnParent() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var sharedSpanId = UUID_V7_GENERATOR.generate().toString();
            var root = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.span_id", sharedSpanId))
                    .build();
            var middle = childOf(root);
            var leaf = childOf(middle).toBuilder()
                    .addAttributes(stringAttribute("opik.span_id", sharedSpanId))
                    .build();

            sendProtobufTraces(List.of(root, middle, leaf), projectName, workspaceName, okApikey, true, null);

            // Linking the middle span under the shared id would make it the parent of a span with that same id
            var mappedTraceId = opikTraceIdOf(root);
            var expectedMiddle = expectedSpan(middle, mappedTraceId);
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .contains(expectedMiddle);
        }

        @Test
        @DisplayName("a child of two spans that share its parent id but name different projects goes to the header project")
        void childOfDuplicatedSpansWithDifferentProjectsGoesToTheHeaderProject() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var headerProject = "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var parent = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();
            var parentInProjectA = parent.toBuilder()
                    .addAttributes(projectNameAttribute("project-a-" + RandomStringUtils.secure().nextAlphanumeric(20)))
                    .build();
            // A later start keeps the two projects' Opik trace ids apart: they derive from each project's earliest span
            var parentInProjectB = parent.toBuilder()
                    .setStartTimeUnixNano(parent.getStartTimeUnixNano() + 1_000_000L)
                    .addAttributes(projectNameAttribute("project-b-" + RandomStringUtils.secure().nextAlphanumeric(20)))
                    .build();
            var child = childOf(parent);

            sendProtobufTraces(List.of(parentInProjectA, parentInProjectB, child), headerProject, workspaceName,
                    okApikey, true, null);

            // The request does not say which of the two spans is the child's parent, so it gets neither project
            var mappedTraceId = opikTraceIdOf(child);
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, headerProject, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan(child, mappedTraceId)));
        }

        @Test
        @DisplayName("a child of two spans that share its parent id but join different traces joins neither")
        void childOfDuplicatedSpansWithDifferentTracesJoinsNeither() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var parent = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();
            // Distinct opik.span_id values, so the two spans have different Opik ids and only their OTel ids collide
            var parentInTraceA = parent.toBuilder()
                    .addAttributes(stringAttribute("opik.trace_id", UUID_V7_GENERATOR.generate().toString()))
                    .addAttributes(stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()))
                    .build();
            var parentInTraceB = parent.toBuilder()
                    .addAttributes(stringAttribute("opik.trace_id", UUID_V7_GENERATOR.generate().toString()))
                    .addAttributes(stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()))
                    .build();
            var child = childOf(parent);

            sendProtobufTraces(List.of(parentInTraceA, parentInTraceB, child), projectName, workspaceName, okApikey,
                    true, null);

            // The request does not say which of the two spans is the child's parent, so the child keeps its own trace
            var mappedTraceId = opikTraceIdOf(parent);
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expectedSpan(child, mappedTraceId)));
        }

        @Test
        @DisplayName("a root span exported after its child goes to the header project the child's trace already lives in, from the trace id mapping")
        void rootExportedAfterItsChildGoesToTheHeaderProjectItsTraceLivesIn() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var headerProject = "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var root = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(projectNameAttribute(
                            "root-project-" + RandomStringUtils.secure().nextAlphanumeric(20)))
                    .build();
            var child = childOf(root);

            // The child ends first, so it is exported alone and stored in the header project
            sendProtobufTraces(List.of(child), headerProject, workspaceName, okApikey, true, null);
            sendProtobufTraces(List.of(root), headerProject, workspaceName, okApikey, true, null);

            // The root names another project, but its trace already lives in the header project, so it joins it there
            var mappedTraceId = opikTraceIdOf(child);
            var expectedRoot = expectedSpan(root, mappedTraceId);
            var expectedChild = expectedSpan(child, mappedTraceId).toBuilder()
                    .parentSpanId(expectedRoot.id())
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(mappedTraceId, headerProject, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(List.of(expectedRoot, expectedChild));
        }

        @ParameterizedTest(name = "trace in the header project {0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("a span attached with opik.trace_id goes to the header project when its existing trace lives there, else keeps its own project")
        void spanAttachedToATraceInTheHeaderProjectGoesThere(boolean requestNamesTraceProject) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var traceProject = "trace-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var spanProject = "span-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var existingTraceId = UUID_V7_GENERATOR.generate();
            traceResourceClient.createTrace(Trace.builder()
                    .id(existingTraceId)
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectName(traceProject)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build(), okApikey, workspaceName);

            var request = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("opik.trace_id", existingTraceId.toString()))
                    .addAttributes(projectNameAttribute(spanProject))
                    .build();
            var upstream = childOf(request);
            var headerProject = requestNamesTraceProject
                    ? traceProject
                    : "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20);

            sendProtobufTraces(List.of(request, upstream), headerProject, workspaceName, okApikey, true, null);

            // Only the header project is looked up: a trace in any other project leaves the span in its own project
            var expectedProject = requestNamesTraceProject ? traceProject : spanProject;
            var mappedTraceId = opikTraceIdOf(request);
            var expectedRequest = expectedSpan(request, mappedTraceId);
            var expectedUpstream = expectedSpan(upstream, mappedTraceId).toBuilder()
                    .traceId(existingTraceId)
                    .parentSpanId(expectedRequest.id())
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(existingTraceId, expectedProject, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(List.of(expectedRequest, expectedUpstream));
        }

        @Test
        @DisplayName("a span attached with opik.trace_id to a trace not stored yet, and no project, keeps the header project with its descendants, not its ancestor's")
        void spanAttachedWithOpikTraceIdKeepsTheHeaderProject() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            // The SDK has not stored the trace or its span yet, so no lookup places the OTel trace
            var headerProject = "header-project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var existingTraceId = UUID_V7_GENERATOR.generate();
            var existingSpanId = UUID_V7_GENERATOR.generate();

            var root = Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(projectNameAttribute(
                            "root-project-" + RandomStringUtils.secure().nextAlphanumeric(20)))
                    .build();
            var attached = childOf(root).toBuilder()
                    .addAttributes(stringAttribute("opik.trace_id", existingTraceId.toString()))
                    .addAttributes(stringAttribute("opik.span_id", UUID_V7_GENERATOR.generate().toString()))
                    .addAttributes(stringAttribute("opik.parent_span_id", existingSpanId.toString()))
                    .build();
            var descendant = childOf(attached);

            sendProtobufTraces(List.of(root, attached, descendant), headerProject, workspaceName, okApikey, true,
                    null);

            // the header project's spans start with the attached span, so their trace id mapping starts there too
            var mappedTraceId = opikTraceIdOf(attached);
            var expectedAttached = expectedSpan(attached, mappedTraceId);
            var expectedDescendant = expectedSpan(descendant, mappedTraceId).toBuilder()
                    .traceId(existingTraceId)
                    .parentSpanId(expectedAttached.id())
                    .build();

            assertThat(spanResourceClient.getByTraceIdAndProject(existingTraceId, headerProject, workspaceName,
                    okApikey).content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(List.of(expectedAttached, expectedDescendant));
        }

        @Test
        @DisplayName("unmapped attributes go to metadata on agentgateway spans and to input on other spans of the same request")
        void unmappedAttributesByScopeOfEachSpan() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var otherScope = RandomStringUtils.secure().nextAlphanumeric(10);
            var gatewaySpan = spanWithUnmappedAttributes();
            var otherSpan = spanWithUnmappedAttributes();
            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .setScope(InstrumentationScope.newBuilder().setName("agentgateway"))
                                    .addSpans(gatewaySpan))
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .setScope(InstrumentationScope.newBuilder().setName(otherScope))
                                    .addSpans(otherSpan)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            assertUnmappedAttributesStoredIn(gatewaySpan, "agentgateway", true, projectName, workspaceName);
            assertUnmappedAttributesStoredIn(otherSpan, otherScope, false, projectName, workspaceName);
        }

        private Span spanWithUnmappedAttributes() {
            return Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAttributes(stringAttribute("gen_ai.prompt", "[{\"role\":\"user\",\"content\":\"%s\"}]"
                            .formatted(RandomStringUtils.secure().nextAlphanumeric(20))))
                    .addAttributes(stringAttribute("gen_ai.request.model",
                            RandomStringUtils.secure().nextAlphanumeric(10)))
                    .addAttributes(stringAttribute("route", RandomStringUtils.secure().nextAlphanumeric(10)))
                    .addAttributes(stringAttribute("http.path", "/" + RandomStringUtils.secure().nextAlphanumeric(10)))
                    .build();
        }

        private void assertUnmappedAttributesStoredIn(Span otelSpan, String scopeName, boolean unmappedToMetadata,
                String projectName, String workspaceName) {
            var attributes = otelSpan.getAttributesList().stream()
                    .collect(Collectors.toMap(KeyValue::getKey, attribute -> attribute.getValue().getStringValue()));
            var input = JsonUtils.createObjectNode();
            input.set("gen_ai.prompt", JsonUtils.getJsonNodeFromString(attributes.get("gen_ai.prompt")));
            var metadata = JsonUtils.createObjectNode();
            metadata.put("integration", "agentgateway");
            metadata.put("otel.scope.name", scopeName);
            var unmappedBucket = unmappedToMetadata ? metadata : input;
            unmappedBucket.put("route", attributes.get("route"));
            unmappedBucket.put("http.path", attributes.get("http.path"));

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expected = expectedSpan(otelSpan, opikTraceId).toBuilder()
                    .model(attributes.get("gen_ai.request.model"))
                    .type(SpanType.llm)
                    .input(input)
                    .metadata(withOtelIds(metadata, otelSpan))
                    .build();
            assertThat(spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName, okApikey)
                    .content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .isEqualTo(List.of(expected));
        }

        private com.comet.opik.api.Span expectedSpan(Span otelSpan, UUID opikTraceId) {
            return OpenTelemetryMapper
                    .toOpikSpan(otelSpan, OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceId, null)
                    .toBuilder()
                    .environment("")
                    .build();
        }

        private Span childOf(Span parent) {
            return parent.toBuilder()
                    .clearAttributes()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setParentSpanId(parent.getSpanId())
                    .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                    .setStartTimeUnixNano(parent.getStartTimeUnixNano() + 100_000_000L)
                    .build();
        }

        @Test
        @DisplayName("environment comes from opik.environment, then deployment.environment.name, then deployment.environment, span before resource")
        void environmentResolvesFromSpanAndResourceAttributes() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var resourceDeployment = "resource-deployment-" + UUID.randomUUID();
            var resourceOpik = "resource-opik-" + UUID.randomUUID();
            var resourceLegacy = "resource-legacy-" + UUID.randomUUID();
            var spanOpik = "span-opik-" + UUID.randomUUID();
            var spanDeployment = "span-deployment-" + UUID.randomUUID();

            var resourceDeploymentSet = rootAndChild();
            var spanOpikSet = rootAndChild(attribute("opik.environment", spanOpik));
            var spanDeploymentSet = rootAndChild(attribute("deployment.environment.name", spanDeployment));
            var tooLongSpanOpikSet = rootAndChild(attribute("opik.environment", "a".repeat(151)));
            var resourceOpikBeatsSpanDeployment = rootAndChild(
                    attribute("deployment.environment.name", spanDeployment));
            var resourceLegacySet = rootAndChild();
            var noneSet = rootAndChild();

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("deployment.environment.name", resourceDeployment)))
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .addAllSpans(resourceDeploymentSet)
                                    .addAllSpans(spanOpikSet)
                                    .addAllSpans(spanDeploymentSet)
                                    .addAllSpans(tooLongSpanOpikSet)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("opik.environment", resourceOpik))
                                    .addAttributes(attribute("deployment.environment", resourceLegacy)))
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(resourceOpikBeatsSpanDeployment)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("deployment.environment", resourceLegacy)))
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(resourceLegacySet)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(noneSet)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var deploymentMetadata = JsonUtils.createObjectNode().put("deployment.environment.name",
                    resourceDeployment);
            var legacyMetadata = JsonUtils.createObjectNode().put("deployment.environment", resourceLegacy);
            assertTraceStoredInProject(resourceDeploymentSet, projectName, workspaceName, resourceDeployment,
                    deploymentMetadata);
            assertTraceStoredInProject(spanOpikSet, projectName, workspaceName, spanOpik, deploymentMetadata);
            assertTraceStoredInProject(spanDeploymentSet, projectName, workspaceName, spanDeployment,
                    deploymentMetadata);
            assertTraceStoredInProject(tooLongSpanOpikSet, projectName, workspaceName, resourceDeployment,
                    deploymentMetadata);
            assertTraceStoredInProject(resourceOpikBeatsSpanDeployment, projectName, workspaceName, resourceOpik,
                    legacyMetadata);
            assertTraceStoredInProject(resourceLegacySet, projectName, workspaceName, resourceLegacy,
                    legacyMetadata);
            assertTraceStoredInProject(noneSet, projectName, workspaceName, "");
        }

        @Test
        @DisplayName("structured attribute values are stored as JSON: GenAI messages as key/value lists, arrays of any type and bytes")
        void structuredAttributeValuesAreStoredAsJson() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var question = RandomStringUtils.secure().nextAlphanumeric(20);
            var answer = RandomStringUtils.secure().nextAlphanumeric(20);
            var number = RandomUtils.secure().randomInt();
            var flag = RandomUtils.secure().randomBoolean();
            var ratio = RandomUtils.secure().randomDouble();
            var text = RandomStringUtils.secure().nextAlphanumeric(10);
            var bytes = RandomUtils.secure().randomBytes(32);

            var rootSpan = rootAndChild().getFirst();
            var span = rootSpan.toBuilder()
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.input.messages")
                            .setValue(array(message("user", question))))
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.output.messages")
                            .setValue(array(message("assistant", answer))))
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.metadata.mixed")
                            .setValue(array(
                                    AnyValue.newBuilder().setIntValue(number).build(),
                                    AnyValue.newBuilder().setBoolValue(flag).build(),
                                    AnyValue.newBuilder().setDoubleValue(ratio).build(),
                                    AnyValue.newBuilder().setStringValue(text).build())))
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.metadata.bytes")
                            .setValue(AnyValue.newBuilder().setBytesValue(ByteString.copyFrom(bytes))))
                    .build();

            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(span)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedMetadata = JsonUtils.createObjectNode();
            expectedMetadata.set("mixed", JsonUtils.createArrayNode().add(number).add(flag).add(ratio).add(text));
            expectedMetadata.put("bytes", Base64.getEncoder().encodeToString(bytes));
            var opikTraceId = opikTraceIdOf(span);
            var mappedRootSpan = OpenTelemetryMapper.toOpikSpan(rootSpan,
                    OpenTelemetryMapper.extractOpikIdAttributes(rootSpan), opikTraceId, null);
            var expectedSpan = mappedRootSpan.toBuilder()
                    .type(SpanType.llm)
                    .input(expectedMessages("user", question))
                    .output(expectedMessages("assistant", answer))
                    .metadata(withOtelIds(expectedMetadata, rootSpan))
                    .environment("")
                    .createdAt(beforeExport)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(mappedRootSpan.startTime(),
                            mappedRootSpan.endTime()))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        private JsonNode expectedMessages(String role, String content) {
            var part = JsonUtils.createObjectNode().put("type", "text").put("content", content);
            var message = JsonUtils.createObjectNode().put("role", role);
            message.set("parts", JsonUtils.createArrayNode().add(part));
            var messages = JsonUtils.createObjectNode();
            messages.set("messages", JsonUtils.createArrayNode().add(message));
            return messages;
        }

        private AnyValue message(String role, String content) {
            return AnyValue.newBuilder()
                    .setKvlistValue(KeyValueList.newBuilder()
                            .addValues(KeyValue.newBuilder()
                                    .setKey("role")
                                    .setValue(AnyValue.newBuilder().setStringValue(role)))
                            .addValues(KeyValue.newBuilder()
                                    .setKey("parts")
                                    .setValue(array(AnyValue.newBuilder()
                                            .setKvlistValue(KeyValueList.newBuilder()
                                                    .addValues(KeyValue.newBuilder()
                                                            .setKey("type")
                                                            .setValue(AnyValue.newBuilder().setStringValue("text")))
                                                    .addValues(KeyValue.newBuilder()
                                                            .setKey("content")
                                                            .setValue(AnyValue.newBuilder()
                                                                    .setStringValue(content))))
                                            .build()))))
                    .build();
        }

        private AnyValue array(AnyValue... values) {
            return AnyValue.newBuilder()
                    .setArrayValue(ArrayValue.newBuilder().addAllValues(List.of(values)))
                    .build();
        }

        @Test
        @DisplayName("GenAI blob parts over the attachment threshold are stored as span and trace attachments, and read back inline")
        void genAiBlobPartsAreStoredAsAttachments() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var question = RandomStringUtils.secure().nextAlphanumeric(20);
            var png = AttachmentPayloadUtilsTest.createLargePngBase64();
            var gif = AttachmentPayloadUtilsTest.createLargeGifBase64();
            var conversation = RandomStringUtils.secure().nextAlphanumeric(10);
            var pngBytes = Base64.getDecoder().decode(png);
            var gifBytes = Base64.getDecoder().decode(gif);

            var rootSpan = rootAndChild().getFirst();
            var span = rootSpan.toBuilder()
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.input.messages")
                            .setValue(array(messageWithParts("user",
                                    part(Map.of("type", stringValue("text"), "content", stringValue(question))),
                                    blobPart("image/png", AnyValue.newBuilder()
                                            .setBytesValue(ByteString.copyFrom(pngBytes))
                                            .build())))))
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("gen_ai.output.messages")
                            .setValue(array(messageWithParts("assistant", blobPart("image/gif", stringValue(gif))))))
                    .addAttributes(KeyValue.newBuilder()
                            .setKey("opik.metadata.conversation")
                            .setValue(stringValue(conversation)))
                    .build();

            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(span)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(span);
            var mappedRootSpan = OpenTelemetryMapper.toOpikSpan(rootSpan,
                    OpenTelemetryMapper.extractOpikIdAttributes(rootSpan), opikTraceId, null);
            var expectedSpan = mappedRootSpan.toBuilder()
                    .type(SpanType.llm)
                    .input(blobMessages("user", question, "image/png", png))
                    .output(blobMessages("assistant", null, "image/gif", gif))
                    .metadata(withOtelIds(JsonUtils.createObjectNode().put("conversation", conversation), rootSpan))
                    .environment("")
                    .createdAt(beforeExport)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(mappedRootSpan.startTime(),
                            mappedRootSpan.endTime()))
                    .build();

            // Reading reinjects the attachments, so the span reads back as it was sent once they are uploaded
            Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).atMost(30, TimeUnit.SECONDS)
                    .untilAsserted(() -> SpanAssertions.assertSpan(
                            spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                                    okApikey).content(),
                            List.of(expectedSpan), USER));

            var projectId = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content().getFirst().projectId();
            var spanAttachments = assertBlobAttachments(projectId, EntityType.SPAN, expectedSpan.id(), workspaceName,
                    pngBytes.length, gifBytes.length);
            var traceAttachments = assertBlobAttachments(projectId, EntityType.TRACE, opikTraceId, workspaceName,
                    pngBytes.length, gifBytes.length);

            // Stored, the blob content is a reference to its attachment
            var expectedStrippedSpan = expectedSpan.toBuilder()
                    .input(blobMessages("user", question, "image/png", "[%s]".formatted(spanAttachments.getFirst())))
                    .output(blobMessages("assistant", null, "image/gif", "[%s]".formatted(spanAttachments.getLast())))
                    .build();
            SpanAssertions.assertSpan(
                    spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName, okApikey,
                            false, true).content(),
                    List.of(expectedStrippedSpan), USER);

            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(expectedSpan.name())
                    .startTime(expectedSpan.startTime())
                    .endTime(expectedSpan.endTime())
                    .input(blobMessages("user", question, "image/png", "[%s]".formatted(traceAttachments.getFirst())))
                    .output(blobMessages("assistant", null, "image/gif", "[%s]".formatted(traceAttachments.getLast())))
                    .metadata(withoutOtelSpanId(expectedSpan.metadata()))
                    .tags(expectedSpan.tags())
                    .errorInfo(expectedSpan.errorInfo())
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();
            assertThat(traceResourceClient.getById(opikTraceId, workspaceName, okApikey, true))
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);
        }

        /**
         * Waits for the PNG input and the GIF output attachments of an entity, asserts them, and returns their file
         * names, input first.
         */
        private List<String> assertBlobAttachments(UUID projectId, EntityType entityType, UUID entityId,
                String workspaceName, long pngSize, long gifSize) {
            var path = Base64.getUrlEncoder().encodeToString(baseURI.getBytes());
            var attachments = new AtomicReference<List<Attachment>>();
            Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).atMost(30, TimeUnit.SECONDS)
                    .untilAsserted(() -> {
                        attachments.set(attachmentResourceClient.attachmentList(projectId, entityType, entityId, path,
                                okApikey, workspaceName, HttpStatus.SC_OK).content());
                        assertThat(attachments.get()).hasSize(2);
                    });

            var inputFileRegex = "input-attachment-1-\\d+\\.png";
            var outputFileRegex = "output-attachment-1-\\d+\\.gif";
            assertThat(attachments.get())
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields("link", "fileName")
                    .containsExactlyInAnyOrder(
                            Attachment.builder().fileSize(pngSize).mimeType("image/png").build(),
                            Attachment.builder().fileSize(gifSize).mimeType("image/gif").build());
            // The file names carry an upload timestamp: every attachment's name must match one of the two patterns
            assertThat(attachments.get()).satisfiesExactlyInAnyOrder(
                    attachment -> assertThat(attachment.fileName()).matches(inputFileRegex),
                    attachment -> assertThat(attachment.fileName()).matches(outputFileRegex));
            return List.of(fileNameMatching(attachments.get(), inputFileRegex),
                    fileNameMatching(attachments.get(), outputFileRegex));
        }

        private String fileNameMatching(List<Attachment> attachments, String regex) {
            return attachments.stream()
                    .map(Attachment::fileName)
                    .filter(fileName -> fileName.matches(regex))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No attachment matches '%s' in '%s'".formatted(regex,
                            attachments)));
        }

        private JsonNode blobMessages(String role, String text, String mimeType, String content) {
            var parts = JsonUtils.createArrayNode();
            if (text != null) {
                parts.add(JsonUtils.createObjectNode().put("type", "text").put("content", text));
            }
            parts.add(JsonUtils.createObjectNode()
                    .put("type", "blob")
                    .put("modality", "image")
                    .put("mime_type", mimeType)
                    .put("content", content));
            var message = JsonUtils.createObjectNode().put("role", role);
            message.set("parts", parts);
            var messages = JsonUtils.createObjectNode();
            messages.set("messages", JsonUtils.createArrayNode().add(message));
            return messages;
        }

        private AnyValue messageWithParts(String role, AnyValue... parts) {
            return part(Map.of("role", stringValue(role), "parts", array(parts)));
        }

        private AnyValue blobPart(String mimeType, AnyValue content) {
            return part(Map.of("type", stringValue("blob"), "modality", stringValue("image"),
                    "mime_type", stringValue(mimeType), "content", content));
        }

        private AnyValue part(Map<String, AnyValue> fields) {
            var values = KeyValueList.newBuilder();
            fields.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> values.addValues(KeyValue.newBuilder()
                            .setKey(entry.getKey())
                            .setValue(entry.getValue())));
            return AnyValue.newBuilder().setKvlistValue(values).build();
        }

        private AnyValue stringValue(String value) {
            return AnyValue.newBuilder().setStringValue(value).build();
        }

        @Test
        @DisplayName("resource attributes and the instrumentation scope are stored flat in the span and trace metadata, span metadata wins")
        void resourceAndScopeAttributesAreStoredInMetadata() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var serviceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var serviceVersion = RandomStringUtils.secure().nextAlphanumeric(6);
            var hostCount = RandomUtils.secure().randomInt(1, 100);
            var scopeName = RandomStringUtils.secure().nextAlphanumeric(12);
            var scopeVersion = RandomStringUtils.secure().nextAlphanumeric(5);
            var spanServiceName = RandomStringUtils.secure().nextAlphanumeric(10);

            var spans = rootAndChild();
            var trace = List.of(spans.getFirst(), spans.getLast().toBuilder()
                    .addAttributes(attribute("opik.metadata.service.name", spanServiceName))
                    .build());

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("service.name", serviceName))
                                    .addAttributes(attribute("service.version", serviceVersion))
                                    .addAttributes(KeyValue.newBuilder()
                                            .setKey("host.count")
                                            .setValue(AnyValue.newBuilder().setIntValue(hostCount)))
                                    .addAttributes(attribute("opik.metadata.team", UUID.randomUUID().toString()))
                                    .addAttributes(attribute("opik.metadata.",
                                            "{\"thread_id\":\"" + UUID.randomUUID() + "\"}"))
                                    .addAttributes(attribute("cipx", "{\"call\":{}}"))
                                    .addAttributes(attribute("opik.metadata.cipx", "{\"call\":{}}"))
                                    .addAttributes(attribute("model", RandomStringUtils.secure().nextAlphanumeric(8)))
                                    .addAttributes(attribute("opik.project_name", projectName))
                                    .addAttributes(attribute("thread_id", UUID.randomUUID().toString()))
                                    .addAttributes(attribute("opik.metadata.thread_id", UUID.randomUUID().toString()))
                                    .addAttributes(attribute("gen_ai.operation.name", "invoke_agent"))
                                    .addAttributes(attribute("opik.metadata.opentelemetry.events", "[]"))
                                    .addAttributes(attribute("_opik_graph_definition", "{}"))
                                    .addAttributes(attribute("opik.metadata._opik", "{}"))
                                    .addAttributes(
                                            attribute("integration", RandomStringUtils.secure().nextAlphanumeric(8)))
                                    .addAttributes(attribute("opik.metadata.integration",
                                            RandomStringUtils.secure().nextAlphanumeric(8)))
                                    .addAttributes(
                                            attribute("server.address", RandomStringUtils.secure().nextAlphanumeric(8)))
                                    .addAttributes(attribute("opik.metadata.server.address",
                                            RandomStringUtils.secure().nextAlphanumeric(8))))
                            .addScopeSpans(ScopeSpans.newBuilder()
                                    .setScope(InstrumentationScope.newBuilder()
                                            .setName(scopeName)
                                            .setVersion(scopeVersion))
                                    .addAllSpans(trace)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    "header-project-" + UUID.randomUUID(), workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedResourceMetadata = JsonUtils.createObjectNode()
                    .put("integration", scopeName)
                    .put("service.name", serviceName)
                    .put("service.version", serviceVersion)
                    .put("host.count", hostCount)
                    .put("otel.scope.name", scopeName)
                    .put("otel.scope.version", scopeVersion);
            assertTraceStoredInProject(trace, projectName, workspaceName, "", expectedResourceMetadata);
        }

        @Test
        @DisplayName("a span attribute wins over a resource attribute stored under the same metadata key")
        void spanAttributeWinsOverResourceAttributeOfTheSameKey() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var resourceVersion = RandomStringUtils.secure().nextAlphanumeric(6);
            var resourceSessionId = RandomStringUtils.secure().nextAlphanumeric(10);
            var trace = rootAndChild(
                    attribute("gen_ai.prompt.version", RandomStringUtils.secure().nextAlphanumeric(6)),
                    attribute("mcp.session.id", RandomStringUtils.secure().nextAlphanumeric(10)));

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("gen_ai.prompt.version", resourceVersion))
                                    .addAttributes(attribute("mcp.session.id", resourceSessionId)))
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(trace)))
                    .build();

            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            // The span's own values overwrite these in the expected metadata
            var expectedResourceMetadata = JsonUtils.createObjectNode()
                    .put("gen_ai.prompt.version", resourceVersion)
                    .put("mcp.session.id", resourceSessionId);
            assertTraceStoredInProject(trace, projectName, workspaceName, "", expectedResourceMetadata);
        }

        @Test
        @DisplayName("span links are stored in the span and trace metadata, without changing the parent or the trace")
        void spanLinksAreStoredInMetadata() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var linkedTraceId = RandomUtils.secure().randomBytes(16);
            var linkedSpanId = RandomUtils.secure().randomBytes(8);
            var otherTraceId = RandomUtils.secure().randomBytes(16);
            var otherSpanId = RandomUtils.secure().randomBytes(8);
            var traceState = "vendor=" + RandomStringUtils.secure().nextAlphanumeric(8);
            var linkKind = RandomStringUtils.secure().nextAlphanumeric(10);
            var linkCount = RandomUtils.secure().randomInt(1, 100);

            var spans = rootAndChild();
            var root = spans.getFirst().toBuilder()
                    .addLinks(Span.Link.newBuilder()
                            .setTraceId(ByteString.copyFrom(linkedTraceId))
                            .setSpanId(ByteString.copyFrom(linkedSpanId))
                            .setTraceState(traceState)
                            .addAttributes(attribute("link.kind", linkKind))
                            .addAttributes(KeyValue.newBuilder()
                                    .setKey("link.count")
                                    .setValue(AnyValue.newBuilder().setIntValue(linkCount))))
                    .addLinks(Span.Link.newBuilder()
                            .setTraceId(ByteString.copyFrom(otherTraceId))
                            .setSpanId(ByteString.copyFrom(otherSpanId)))
                    .build();
            var child = spans.getLast();

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("opentelemetry.links", "[]")))
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(List.of(root, child))))
                    .build();
            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedLinks = JsonUtils.createArrayNode();
            expectedLinks.addObject()
                    .put("trace_id", HexFormat.of().formatHex(linkedTraceId))
                    .put("span_id", HexFormat.of().formatHex(linkedSpanId))
                    .put("trace_state", traceState)
                    .set("attributes", JsonUtils.createObjectNode()
                            .put("link.kind", linkKind)
                            .put("link.count", linkCount));
            expectedLinks.addObject()
                    .put("trace_id", HexFormat.of().formatHex(otherTraceId))
                    .put("span_id", HexFormat.of().formatHex(otherSpanId));
            var expectedRootMetadata = JsonUtils.createObjectNode().set("opentelemetry.links", expectedLinks);

            var opikTraceId = opikTraceIdOf(root);
            var expectedSpans = Stream.of(root, child)
                    .map(otelSpan -> {
                        var mappedSpan = OpenTelemetryMapper.toOpikSpan(otelSpan,
                                OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceId, null);
                        return mappedSpan.toBuilder()
                                .metadata(withOtelIds(otelSpan == root ? expectedRootMetadata : null, otelSpan))
                                .environment("")
                                .build();
                    })
                    .toList();
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSpans);

            var expectedRoot = expectedSpans.getFirst();
            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(expectedRoot.name())
                    .startTime(expectedRoot.startTime())
                    .endTime(expectedRoot.endTime())
                    .metadata(withOtelTraceId(expectedRootMetadata, root))
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();
            var actualTrace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(actualTrace)
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);
        }

        @Test
        @DisplayName("the OTel trace and span ids are stored as hex in the span metadata, the trace id in the trace metadata, and a trace search by the OTel trace id finds the trace")
        void otelIdsAreStoredInMetadataAndTraceSearchFindsTheTrace() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var otelTraceId = RandomUtils.secure().randomBytes(16);
            var rootSpanId = RandomUtils.secure().randomBytes(8);
            var childSpanId = RandomUtils.secure().randomBytes(8);
            var rootStart = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
            var childStart = rootStart.plusMillis(RandomUtils.secure().randomInt(1, 500));
            var end = rootStart.plusSeconds(1);

            var root = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10), otelTraceId, rootSpanId, null,
                    rootStart, end);
            var child = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10), otelTraceId, childSpanId,
                    rootSpanId, childStart, end);
            // Another trace in the same project, which the search must leave out
            var otherRoot = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10),
                    RandomUtils.secure().randomBytes(16), RandomUtils.secure().randomBytes(8), null, rootStart, end);

            sendBatch(Entity.entity(exportRequest(List.of(root, child, otherRoot)).toByteArray(),
                    "application/x-protobuf"), "application/x-protobuf", projectName, workspaceName, okApikey,
                    HttpStatus.SC_OK, null);

            var otelTraceIdHex = HexFormat.of().formatHex(otelTraceId);
            var opikTraceId = opikTraceIdOf(root);
            var opikRootSpanId = OpenTelemetryMapper.convertOtelIdToUUIDv7(rootSpanId, rootStart.toEpochMilli());
            var expectedSpans = List.of(
                    com.comet.opik.api.Span.builder()
                            .id(opikRootSpanId)
                            .traceId(opikTraceId)
                            .name(root.getName())
                            .type(SpanType.general)
                            .startTime(rootStart)
                            .endTime(end)
                            .metadata(JsonUtils.createObjectNode()
                                    .put("otel.trace_id", otelTraceIdHex)
                                    .put("otel.span_id", HexFormat.of().formatHex(rootSpanId)))
                            .source(Source.SDK)
                            .environment("")
                            .build(),
                    com.comet.opik.api.Span.builder()
                            .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(childSpanId, rootStart.toEpochMilli()))
                            .traceId(opikTraceId)
                            .parentSpanId(opikRootSpanId)
                            .name(child.getName())
                            .type(SpanType.general)
                            .startTime(childStart)
                            .endTime(end)
                            .metadata(JsonUtils.createObjectNode()
                                    .put("otel.trace_id", otelTraceIdHex)
                                    .put("otel.span_id", HexFormat.of().formatHex(childSpanId)))
                            .source(Source.SDK)
                            .environment("")
                            .build());
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSpans);

            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(root.getName())
                    .startTime(rootStart)
                    .endTime(end)
                    .metadata(JsonUtils.createObjectNode().put("otel.trace_id", otelTraceIdHex))
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();
            var actualTrace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(actualTrace)
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);

            var actualPage = traceResourceClient.getTraces(projectName, null, okApikey, workspaceName, List.of(),
                    List.of(), 10, Map.of("search", otelTraceIdHex));
            assertThat(actualPage.content())
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .containsExactly(expectedTrace);
        }

        @Test
        @DisplayName("a span with an empty OTel span id stores no otel.span_id")
        void emptyOtelSpanIdIsNotStored() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var otelTraceId = RandomUtils.secure().randomBytes(16);
            var start = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
            var end = start.plusSeconds(1);
            var root = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10), otelTraceId, new byte[0], null, start,
                    end);

            sendBatch(Entity.entity(exportRequest(List.of(root)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(root);
            var expectedSpan = expectedTopLevelSpan(root, opikTraceId).toBuilder()
                    .metadata(withOtelTraceId(null, root))
                    .build();
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        @Test
        @DisplayName("an otel.trace_id or otel.span_id the span sets in its metadata wins over the stored OTel id; the resource can't set them")
        void otelIdsSetInSpanMetadataAreKept() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var otelTraceId = RandomUtils.secure().randomBytes(16);
            var rootSpanId = RandomUtils.secure().randomBytes(8);
            var childSpanId = RandomUtils.secure().randomBytes(8);
            var rootStart = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
            var childStart = rootStart.plusMillis(RandomUtils.secure().randomInt(1, 500));
            var end = rootStart.plusSeconds(1);
            var rootTraceIdValue = RandomStringUtils.secure().nextAlphanumeric(16);
            var childSpanIdValue = RandomStringUtils.secure().nextAlphanumeric(16);

            var root = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10), otelTraceId, rootSpanId, null,
                    rootStart, end).toBuilder()
                    .addAttributes(attribute("opik.metadata.otel.trace_id", rootTraceIdValue))
                    .build();
            var child = otelSpan(RandomStringUtils.secure().nextAlphanumeric(10), otelTraceId, childSpanId,
                    rootSpanId, childStart, end).toBuilder()
                    .addAttributes(attribute("opik.metadata.otel.span_id", childSpanIdValue))
                    .build();

            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder()
                                    .addAttributes(attribute("otel.trace_id",
                                            RandomStringUtils.secure().nextAlphanumeric(16)))
                                    .addAttributes(attribute("otel.span_id",
                                            RandomStringUtils.secure().nextAlphanumeric(16))))
                            .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(List.of(root, child))))
                    .build();
            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(root);
            var opikRootSpanId = OpenTelemetryMapper.convertOtelIdToUUIDv7(rootSpanId, rootStart.toEpochMilli());
            var expectedSpans = List.of(
                    com.comet.opik.api.Span.builder()
                            .id(opikRootSpanId)
                            .traceId(opikTraceId)
                            .name(root.getName())
                            .type(SpanType.general)
                            .startTime(rootStart)
                            .endTime(end)
                            .metadata(JsonUtils.createObjectNode()
                                    .put("otel.trace_id", rootTraceIdValue)
                                    .put("otel.span_id", HexFormat.of().formatHex(rootSpanId)))
                            .source(Source.SDK)
                            .environment("")
                            .build(),
                    com.comet.opik.api.Span.builder()
                            .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(childSpanId, rootStart.toEpochMilli()))
                            .traceId(opikTraceId)
                            .parentSpanId(opikRootSpanId)
                            .name(child.getName())
                            .type(SpanType.general)
                            .startTime(childStart)
                            .endTime(end)
                            .metadata(JsonUtils.createObjectNode()
                                    .put("otel.trace_id", HexFormat.of().formatHex(otelTraceId))
                                    .put("otel.span_id", childSpanIdValue))
                            .source(Source.SDK)
                            .environment("")
                            .build());
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSpans);

            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(root.getName())
                    .startTime(rootStart)
                    .endTime(end)
                    .metadata(JsonUtils.createObjectNode().put("otel.trace_id", rootTraceIdValue))
                    .source(Source.SDK)
                    .environment("")
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();
            var actualTrace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(actualTrace)
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);
        }

        private Span otelSpan(String name, byte[] traceId, byte[] spanId, byte[] parentSpanId, Instant start,
                Instant end) {
            var builder = Span.newBuilder()
                    .setName(name)
                    .setTraceId(ByteString.copyFrom(traceId))
                    .setSpanId(ByteString.copyFrom(spanId))
                    .setStartTimeUnixNano(TimeUnit.MILLISECONDS.toNanos(start.toEpochMilli()))
                    .setEndTimeUnixNano(TimeUnit.MILLISECONDS.toNanos(end.toEpochMilli()));
            if (parentSpanId != null) {
                builder.setParentSpanId(ByteString.copyFrom(parentSpanId));
            }
            return builder.build();
        }

        @Test
        @DisplayName("opik.span_type overrides the inferred span type, case-insensitively; an unknown value keeps the inferred type")
        void opikSpanTypeOverridesInferredType() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var model = KeyValue.newBuilder()
                    .setKey("gen_ai.request.model")
                    .setValue(AnyValue.newBuilder().setStringValue(RandomStringUtils.secure().nextAlphanumeric(12)))
                    .build();

            var guardrail = rootAndChild().getFirst();
            var tool = rootAndChild().getFirst();
            var llmAsGeneral = rootAndChild(model).getFirst();
            var unknown = rootAndChild(model).getFirst();
            var cases = Map.of(
                    guardrail, Map.entry("guardrail", SpanType.guardrail),
                    tool, Map.entry("TOOL", SpanType.tool),
                    llmAsGeneral, Map.entry("general", SpanType.general),
                    unknown, Map.entry(RandomStringUtils.secure().nextAlphanumeric(10), SpanType.llm));

            var beforeExport = Instant.now();
            var sent = cases.entrySet().stream()
                    .map(entry -> entry.getKey().toBuilder()
                            .addAttributes(attribute("opik.span_type", entry.getValue().getKey()))
                            .build())
                    .toList();
            sendBatch(Entity.entity(exportRequest(sent).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            cases.forEach((otelSpan, typeCase) -> {
                var opikTraceId = opikTraceIdOf(otelSpan);
                var mappedSpan = OpenTelemetryMapper.toOpikSpan(otelSpan,
                        OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceId, null);
                var expectedSpan = mappedSpan.toBuilder()
                        .type(typeCase.getValue())
                        .environment("")
                        .createdAt(beforeExport)
                        .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(mappedSpan.startTime(),
                                mappedSpan.endTime()))
                        .build();
                var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName,
                        workspaceName, okApikey).content();
                SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
            });
        }

        Stream<Arguments> genAiOperationNameSetsSpanType() {
            var toolName = RandomStringUtils.secure().nextAlphanumeric(10);
            var instructions = RandomStringUtils.secure().nextAlphanumeric(20);
            var model = RandomStringUtils.secure().nextAlphanumeric(10);
            var customOperation = RandomStringUtils.secure().nextAlphanumeric(10);
            return Stream.of(
                    arguments("chat", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    arguments("text_completion", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    arguments("generate_content", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    arguments("embeddings", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    // Content capture off: only the tool name, which alone used to leave the span general.
                    arguments("execute_tool", List.of(attribute("gen_ai.tool.name", toolName)), SpanType.tool,
                            Map.of("name", toolName), Map.of(), null),
                    // The system instructions would type the span llm.
                    arguments("invoke_agent", List.of(attribute("gen_ai.system_instructions", instructions)),
                            SpanType.general, Map.of(), Map.of("gen_ai.system_instructions", instructions), null),
                    arguments("create_agent", List.of(), SpanType.general, Map.of(), Map.of(), null),
                    arguments("invoke_workflow", List.of(), SpanType.general, Map.of(), Map.of(), null),
                    arguments("retrieval", List.of(), SpanType.general, Map.of(), Map.of(), null),
                    arguments("realtime_inference", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    // The model attribute would type these llm: none of them is a model call.
                    arguments("user_speech", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("fetch_response", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("invoke_runner", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("plan", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("search_memory", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("create_memory", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("update_memory", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("upsert_memory", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("delete_memory", List.of(attribute("gen_ai.request.model", model)), SpanType.general,
                            Map.of(), Map.of(), model),
                    arguments("create_memory_store", List.of(attribute("gen_ai.request.model", model)),
                            SpanType.general, Map.of(), Map.of(), model),
                    arguments("delete_memory_store", List.of(attribute("gen_ai.request.model", model)),
                            SpanType.general, Map.of(), Map.of(), model),
                    arguments("Chat", List.of(), SpanType.llm, Map.of(), Map.of(), null),
                    arguments("EXECUTE_TOOL", List.of(), SpanType.tool, Map.of(), Map.of(), null),
                    arguments(customOperation, List.of(attribute("gen_ai.request.model", model)), SpanType.llm,
                            Map.of(), Map.of(), model),
                    arguments(customOperation, List.of(), SpanType.general, Map.of(), Map.of(), null),
                    arguments("execute_tool", List.of(attribute("opik.span_type", "guardrail")), SpanType.guardrail,
                            Map.of(), Map.of(), null));
        }

        @ParameterizedTest(name = "gen_ai.operation.name {0} types the span")
        @MethodSource
        @DisplayName("a well-known gen_ai.operation.name sets the span type, a custom one keeps the inferred type, opik.span_type wins")
        void genAiOperationNameSetsSpanType(String operationName, List<KeyValue> attributes, SpanType expectedType,
                Map<String, String> expectedMetadata, Map<String, String> expectedInput, String expectedModel) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var otelSpan = topLevelSpan(Stream.concat(
                    Stream.of(attribute("gen_ai.operation.name", operationName)), attributes.stream()).toList());
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<>(expectedMetadata);
            metadata.put("gen_ai.operation.name", operationName);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(expectedType)
                    .model(expectedModel)
                    .metadata(withOtelIds(JsonUtils.valueToTree(metadata), otelSpan))
                    .input(expectedInput.isEmpty() ? null : JsonUtils.getMapper().valueToTree(expectedInput))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        Stream<Arguments> timeToFirstChunkSetsTtft() {
            var millis = RandomUtils.secure().randomInt(1, 10_000);
            var seconds = RandomUtils.secure().randomInt(1, 60);
            return Stream.of(
                    arguments("seconds as a double", AnyValue.newBuilder().setDoubleValue(millis / 1_000.0).build(),
                            millis / 1_000.0 * 1_000),
                    arguments("seconds as an int", AnyValue.newBuilder().setIntValue(seconds).build(),
                            seconds * 1_000.0),
                    arguments("negative", AnyValue.newBuilder().setDoubleValue(-millis / 1_000.0).build(), null),
                    arguments("NaN", AnyValue.newBuilder().setDoubleValue(Double.NaN).build(), null),
                    arguments("infinite", AnyValue.newBuilder().setDoubleValue(Double.POSITIVE_INFINITY).build(),
                            null),
                    arguments("overflowing once in milliseconds",
                            AnyValue.newBuilder().setDoubleValue(Double.MAX_VALUE).build(), null),
                    arguments("not a number", AnyValue.newBuilder()
                            .setStringValue(RandomStringUtils.secure().nextAlphanumeric(10)).build(), null));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("gen_ai.response.time_to_first_chunk, in seconds, sets the span ttft in milliseconds and isn't kept in the output")
        void timeToFirstChunkSetsTtft(String description, AnyValue timeToFirstChunk, Double expectedTtft) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var otelSpan = topLevelSpan(List.of(KeyValue.newBuilder()
                    .setKey("gen_ai.response.time_to_first_chunk")
                    .setValue(timeToFirstChunk)
                    .build()));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .ttft(expectedTtft)
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        Stream<Arguments> semconvProviderNameIsResolvedAndPriced() {
            return Stream.of(
                    arguments("moonshot_ai", "kimi-k2.5", "moonshot", new BigDecimal("6e-7"),
                            new BigDecimal("3e-6")));
        }

        @ParameterizedTest(name = "gen_ai.provider.name {0} is stored as {2} and priced")
        @MethodSource
        @DisplayName("a semconv gen_ai.provider.name value is stored as the Opik provider it names and priced under it")
        void semconvProviderNameIsResolvedAndPriced(String reportedProvider, String model, String expectedProvider,
                BigDecimal inputPrice, BigDecimal outputPrice) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var inputTokens = RandomUtils.secure().randomInt(1_000, 5_000);
            var outputTokens = RandomUtils.secure().randomInt(100, 1_000);
            var otelSpan = topLevelSpan(List.of(
                    attribute("gen_ai.provider.name", reportedProvider),
                    attribute("gen_ai.request.model", model),
                    intAttribute("gen_ai.usage.input_tokens", inputTokens),
                    intAttribute("gen_ai.usage.output_tokens", outputTokens)));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(SpanType.llm)
                    .model(model)
                    .provider(expectedProvider)
                    .usage(Map.of("prompt_tokens", inputTokens, "completion_tokens", outputTokens,
                            "total_tokens", inputTokens + outputTokens))
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of("provider", expectedProvider)),
                            otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
            assertThat(actualSpans.getFirst().totalEstimatedCost())
                    .isEqualByComparingTo(inputPrice.multiply(BigDecimal.valueOf(inputTokens))
                            .add(outputPrice.multiply(BigDecimal.valueOf(outputTokens))));
        }

        Stream<Arguments> providerSpecificAttributesAreMetadata() {
            return Stream.of(
                    arguments("openai", "openai", Map.of(
                            "openai.api.type", "responses",
                            "openai.response.system_fingerprint", RandomStringUtils.secure().nextAlphanumeric(12))),
                    arguments("aws.bedrock", "bedrock", Map.of(
                            "aws.bedrock.guardrail.id", RandomStringUtils.secure().nextAlphanumeric(12),
                            "aws.bedrock.knowledge_base.id", RandomStringUtils.secure().nextAlphanumeric(10))),
                    arguments("azure.ai.inference", "azure.ai.inference", Map.of(
                            "azure.resource_provider.namespace", "Microsoft.CognitiveServices")),
                    arguments("ibm.watsonx.ai", "watsonx", Map.of()));
        }

        @ParameterizedTest(name = "{0} is stored as {1}, its attributes as metadata")
        @MethodSource
        @DisplayName("a semconv gen_ai.provider.name is stored as the Opik provider, provider-specific attributes as metadata")
        void providerSpecificAttributesAreMetadata(String reportedProvider, String expectedProvider,
                Map<String, String> providerAttributes) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var model = RandomStringUtils.secure().nextAlphanumeric(10);
            var attributes = new ArrayList<>(List.of(
                    attribute("gen_ai.provider.name", reportedProvider),
                    attribute("gen_ai.request.model", model)));
            providerAttributes.forEach((key, value) -> attributes.add(attribute(key, value)));
            var otelSpan = topLevelSpan(attributes);
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<>(providerAttributes);
            metadata.put("provider", expectedProvider);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(SpanType.llm)
                    .model(model)
                    .provider(expectedProvider)
                    .metadata(withOtelIds(JsonUtils.valueToTree(metadata), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        Stream<Arguments> mcpSpanAttributesAreMetadata() {
            var toolName = RandomStringUtils.secure().nextAlphanumeric(10);
            var resourceUri = "file:///%s.txt".formatted(RandomStringUtils.secure().nextAlphanumeric(10));
            var query = RandomStringUtils.secure().nextAlphanumeric(20);
            var result = RandomStringUtils.secure().nextAlphanumeric(20);
            return Stream.of(
                    // Without gen_ai.operation.name, tools/call alone makes it a tool span.
                    arguments("tools/call", List.of(
                            attribute("gen_ai.tool.name", toolName),
                            attribute("gen_ai.tool.call.arguments",
                                    JsonUtils.writeValueAsString(Map.of("query", query))),
                            attribute("gen_ai.tool.call.result", JsonUtils.writeValueAsString(Map.of("text", result)))),
                            SpanType.tool,
                            Map.of("name", toolName),
                            Map.of("gen_ai.tool.call.arguments", Map.of("query", query)),
                            Map.of("gen_ai.tool.call.result", Map.of("text", result))),
                    arguments("resources/read", List.of(attribute("mcp.resource.uri", resourceUri)),
                            SpanType.general, Map.of("mcp.resource.uri", resourceUri), Map.of(), Map.of()),
                    arguments("tools/list", List.of(), SpanType.general, Map.of(), Map.of(), Map.of()),
                    // Content capture off: tools/call alone types the span.
                    arguments("tools/call", List.of(), SpanType.tool, Map.of(), Map.of(), Map.of()),
                    // A well-known gen_ai.operation.name wins over tools/call.
                    arguments("tools/call", List.of(attribute("gen_ai.operation.name", "chat")), SpanType.llm,
                            Map.of("gen_ai.operation.name", "chat"), Map.of(), Map.of()),
                    // So does an explicit opik.span_type.
                    arguments("tools/call", List.of(attribute("opik.span_type", "general")), SpanType.general,
                            Map.of(), Map.of(), Map.of()));
        }

        @ParameterizedTest(name = "MCP {0} {1} is {2}")
        @MethodSource
        @DisplayName("MCP and JSON-RPC span attributes are metadata, and an MCP tools/call span is a tool span")
        void mcpSpanAttributesAreMetadata(String method, List<KeyValue> attributes, SpanType expectedType,
                Map<String, Object> expectedMetadata, Map<String, Object> expectedInput,
                Map<String, Object> expectedOutput) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var mcpAttributes = Map.of(
                    "mcp.method.name", method,
                    "mcp.session.id", RandomStringUtils.secure().nextAlphanumeric(16),
                    "mcp.protocol.version", "2025-06-18",
                    "jsonrpc.request.id", RandomStringUtils.secure().nextNumeric(4),
                    "jsonrpc.protocol.version", "2.0",
                    "rpc.status_code", "-32602");
            var spanAttributes = new ArrayList<>(attributes);
            mcpAttributes.forEach((key, value) -> spanAttributes.add(attribute(key, value)));
            var otelSpan = topLevelSpan(spanAttributes);
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<String, Object>(mcpAttributes);
            metadata.putAll(expectedMetadata);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .type(expectedType)
                    .metadata(withOtelIds(JsonUtils.valueToTree(metadata), otelSpan))
                    .input(expectedInput.isEmpty() ? null : JsonUtils.getMapper().valueToTree(expectedInput))
                    .output(expectedOutput.isEmpty() ? null : JsonUtils.getMapper().valueToTree(expectedOutput))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        @Test
        @DisplayName("general peer, network, RPC and error attributes are metadata under their own names, not input")
        void generalTransportAttributesAreMetadata() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var stringAttributes = Map.of(
                    "server.address", "api.%s.com".formatted(RandomStringUtils.secure().nextAlphabetic(8)),
                    "client.address", "10.0.%d.%d".formatted(RandomUtils.secure().randomInt(0, 256),
                            RandomUtils.secure().randomInt(0, 256)),
                    "network.transport", "tcp",
                    "network.protocol.name", "http",
                    "network.protocol.version", "1.1",
                    "network.peer.address", "10.1.%d.%d".formatted(RandomUtils.secure().randomInt(0, 256),
                            RandomUtils.secure().randomInt(0, 256)),
                    "error.type", RandomStringUtils.secure().nextAlphabetic(10),
                    "rpc.system.name", "jsonrpc",
                    "rpc.method", RandomStringUtils.secure().nextAlphabetic(10),
                    "jsonrpc.request.id", RandomStringUtils.secure().nextNumeric(4));
            var intAttributes = Map.of(
                    "server.port", RandomUtils.secure().randomInt(1, 65_536),
                    "client.port", RandomUtils.secure().randomInt(1, 65_536),
                    "network.peer.port", RandomUtils.secure().randomInt(1, 65_536));
            var attributes = new ArrayList<KeyValue>();
            stringAttributes.forEach((key, value) -> attributes.add(attribute(key, value)));
            intAttributes.forEach((key, value) -> attributes.add(intAttribute(key, value)));
            var otelSpan = topLevelSpan(attributes);
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<String, Object>(stringAttributes);
            metadata.putAll(intAttributes);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .metadata(withOtelIds(JsonUtils.valueToTree(metadata), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        @Test
        @DisplayName("an explicit opik.metadata key wins over a transport attribute stored under the same key, whatever their order")
        void explicitMetadataWinsOverTransportAttributeOfTheSameKey() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var explicitMethod = RandomStringUtils.secure().nextAlphabetic(10);
            var explicitTransport = RandomStringUtils.secure().nextAlphabetic(6);
            var rpcSystem = RandomStringUtils.secure().nextAlphabetic(8);
            var otelSpan = topLevelSpan(List.of(
                    attribute("opik.metadata.rpc.method", explicitMethod),
                    attribute("rpc.method", RandomStringUtils.secure().nextAlphabetic(10)),
                    attribute("rpc.system.name", rpcSystem),
                    attribute("network.transport", RandomStringUtils.secure().nextAlphabetic(6)),
                    attribute("opik.metadata.network.transport", explicitTransport)));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of(
                            "rpc.method", explicitMethod,
                            "rpc.system.name", rpcSystem,
                            "network.transport", explicitTransport)), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        @Test
        @DisplayName("A2A span attributes are metadata, not input")
        void a2aSpanAttributesAreMetadata() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var a2aAttributes = Map.of(
                    "a2a.method.name", "SendMessage",
                    "a2a.protocol.version", "1.0",
                    "a2a.tenant", RandomStringUtils.secure().nextAlphanumeric(10),
                    "a2a.message.id", UUID.randomUUID().toString(),
                    "a2a.task.id", UUID.randomUUID().toString(),
                    "a2a.task.state", "TASK_STATE_COMPLETED");
            var referencedTaskIds = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
            var attributes = new ArrayList<KeyValue>();
            a2aAttributes.forEach((key, value) -> attributes.add(attribute(key, value)));
            attributes.add(KeyValue.newBuilder()
                    .setKey("a2a.message.reference_task_ids")
                    .setValue(AnyValue.newBuilder().setArrayValue(ArrayValue.newBuilder()
                            .addAllValues(referencedTaskIds.stream()
                                    .map(taskId -> AnyValue.newBuilder().setStringValue(taskId).build())
                                    .toList())))
                    .build());
            var otelSpan = topLevelSpan(attributes);
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<String, Object>(a2aAttributes);
            metadata.put("a2a.message.reference_task_ids", referencedTaskIds);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .metadata(withOtelIds(JsonUtils.valueToTree(metadata), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        Stream<Arguments> genAiEvaluationOfRootSpanBecomesTraceFeedbackScore() {
            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            // At most 9 decimals, the precision feedback scores are stored with
            var value = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            var label = RandomStringUtils.secure().nextAlphanumeric(10);
            var explanation = RandomStringUtils.secure().nextAlphanumeric(30);
            var evaluation = List.of(
                    attribute("gen_ai.evaluation.name", name),
                    doubleAttribute("gen_ai.evaluation.score.value", value),
                    attribute("gen_ai.evaluation.score.label", label),
                    attribute("gen_ai.evaluation.explanation", explanation));
            var evaluationMetadata = Map.<String, Object>of(
                    "gen_ai.evaluation.name", name,
                    "gen_ai.evaluation.score.value", value,
                    "gen_ai.evaluation.score.label", label,
                    "gen_ai.evaluation.explanation", explanation);
            var evaluationEvent = event("gen_ai.evaluation.result", Stream.concat(evaluation.stream(),
                    Stream.of(attribute("gen_ai.response.id", RandomStringUtils.secure().nextAlphanumeric(16))))
                    .toList());
            var expectedScore = FeedbackScore.builder()
                    .name(name)
                    .value(BigDecimal.valueOf(value))
                    .categoryName(label)
                    .reason(explanation)
                    .source(ScoreSource.SDK)
                    .build();
            var valueOnly = RandomUtils.secure().randomInt(1, 100);
            var eventValue = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            var nineDigits = RandomUtils.secure().randomInt(1, 999_999_998);
            return Stream.of(
                    arguments("gen_ai.evaluation.result event", List.of(), List.of(evaluationEvent), Map.of(),
                            expectedScore),
                    arguments("gen_ai.evaluation.* span attributes", evaluation, List.of(), evaluationMetadata,
                            expectedScore),
                    arguments("an integer value without label or explanation", List.of(),
                            List.of(event("gen_ai.evaluation.result", List.of(
                                    attribute("gen_ai.evaluation.name", name),
                                    KeyValue.newBuilder().setKey("gen_ai.evaluation.score.value")
                                            .setValue(AnyValue.newBuilder().setIntValue(valueOnly)).build()))),
                            Map.of(),
                            FeedbackScore.builder()
                                    .name(name)
                                    .value(BigDecimal.valueOf(valueOnly))
                                    .source(ScoreSource.SDK)
                                    .build()),
                    // The label would route the score to the assertion results, so it isn't used as the category
                    arguments("the suite_assertion label", List.of(),
                            List.of(event("gen_ai.evaluation.result", List.of(
                                    attribute("gen_ai.evaluation.name", name),
                                    doubleAttribute("gen_ai.evaluation.score.value", value),
                                    attribute("gen_ai.evaluation.score.label", "suite_assertion")))),
                            Map.of(),
                            FeedbackScore.builder()
                                    .name(name)
                                    .value(BigDecimal.valueOf(value))
                                    .source(ScoreSource.SDK)
                                    .build()),
                    arguments("an attribute and an event of the same name, the event wins", evaluation,
                            List.of(event("gen_ai.evaluation.result", List.of(
                                    attribute("gen_ai.evaluation.name", name),
                                    doubleAttribute("gen_ai.evaluation.score.value", eventValue)))),
                            evaluationMetadata,
                            FeedbackScore.builder()
                                    .name(name)
                                    .value(BigDecimal.valueOf(eventValue))
                                    .source(ScoreSource.SDK)
                                    .build()),
                    arguments("a value with more than 9 fractional digits, rounded half up", List.of(),
                            List.of(event("gen_ai.evaluation.result", List.of(
                                    attribute("gen_ai.evaluation.name", name),
                                    doubleAttribute("gen_ai.evaluation.score.value",
                                            (nineDigits + 0.6) / 1_000_000_000.0)))),
                            Map.of(),
                            FeedbackScore.builder()
                                    .name(name)
                                    .value(BigDecimal.valueOf(nineDigits + 1, 9))
                                    .source(ScoreSource.SDK)
                                    .build()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("a GenAI evaluation of a root span, as an event or as span attributes, becomes a feedback score on its trace and the event stays raw")
        void genAiEvaluationOfRootSpanBecomesTraceFeedbackScore(String description, List<KeyValue> attributes,
                List<Span.Event> events, Map<String, Object> attributesMetadata, FeedbackScore expectedScore) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var otelSpan = topLevelSpan(attributes).toBuilder().addAllEvents(events).build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var metadata = new HashMap<>(attributesMetadata);
            if (!events.isEmpty()) {
                metadata.put("opentelemetry.events", rawEvents(events));
            }
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(asStoredJson(metadata), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
            assertTrace(workspaceName, okApikey, expectedTraceOf(expectedSpan, List.of(expectedScore)));
        }

        @Test
        @DisplayName("the root span evaluations of one batch spanning two projects score the traces in their own project")
        void genAiEvaluationsOfABatchSpanningTwoProjects() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var fallbackProject = "project-" + UUID.randomUUID();
            var projectNames = List.of("project-" + UUID.randomUUID(), "project-" + UUID.randomUUID());

            var spansByProject = projectNames.stream()
                    .collect(Collectors.toMap(Function.identity(), projectName -> {
                        var evaluation = event("gen_ai.evaluation.result", List.of(
                                attribute("gen_ai.evaluation.name", RandomStringUtils.secure().nextAlphanumeric(10)),
                                doubleAttribute("gen_ai.evaluation.score.value",
                                        RandomUtils.secure().randomInt(0, 1_000) / 1_000.0)));
                        return topLevelSpan(List.of(projectNameAttribute(projectName))).toBuilder()
                                .addEvents(evaluation)
                                .build();
                    }));
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.copyOf(spansByProject.values())).toByteArray(),
                    "application/x-protobuf"), "application/x-protobuf", fallbackProject, workspaceName, okApikey,
                    HttpStatus.SC_OK, null);

            spansByProject.forEach((projectName, otelSpan) -> {
                var evaluation = otelSpan.getEvents(0).getAttributesList();
                var opikTraceId = opikTraceIdOf(otelSpan);
                var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                        .metadata(withOtelIds(rawEventsMetadata(otelSpan.getEventsList()), otelSpan))
                        .build();

                var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                        okApikey).content();
                SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
                assertTrace(workspaceName, okApikey, expectedTraceOf(expectedSpan, List.of(FeedbackScore.builder()
                        .name(evaluation.getFirst().getValue().getStringValue())
                        .value(BigDecimal.valueOf(evaluation.get(1).getValue().getDoubleValue()))
                        .source(ScoreSource.SDK)
                        .build())));
            });
        }

        @Test
        @DisplayName("a resent GenAI evaluation keeps one feedback score, the last evaluation of a name wins")
        void resentGenAiEvaluationKeepsOneFeedbackScore() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            var firstValue = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            var lastValue = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            var otelSpan = topLevelSpan(List.of()).toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", firstValue))))
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", lastValue))))
                    .build();
            var beforeExport = Instant.now();
            var payload = exportRequest(List.of(otelSpan)).toByteArray();
            sendBatch(Entity.entity(payload, "application/x-protobuf"), "application/x-protobuf", projectName,
                    workspaceName, okApikey, HttpStatus.SC_OK, null);
            sendBatch(Entity.entity(payload, "application/x-protobuf"), "application/x-protobuf", projectName,
                    workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(otelSpan.getEventsList()), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
            assertTrace(workspaceName, okApikey, expectedTraceOf(expectedSpan, List.of(FeedbackScore.builder()
                    .name(name)
                    .value(BigDecimal.valueOf(lastValue))
                    .source(ScoreSource.SDK)
                    .build())));
        }

        @Test
        @DisplayName("root spans of two traces sharing one opik.span_id each score their own trace")
        void genAiEvaluationsOfRootSpansSharingAnOpikSpanId() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var sharedSpanId = UUID_V7_GENERATOR.generate().toString();
            var otelSpans = Stream.generate(() -> topLevelSpan(List.of(stringAttribute("opik.span_id", sharedSpanId)))
                    .toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", RandomStringUtils.secure().nextAlphanumeric(10)),
                            doubleAttribute("gen_ai.evaluation.score.value",
                                    RandomUtils.secure().randomInt(0, 1_000) / 1_000.0))))
                    .build())
                    .limit(2)
                    .toList();
            sendBatch(Entity.entity(exportRequest(otelSpans).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            otelSpans.forEach(otelSpan -> {
                var evaluation = otelSpan.getEvents(0).getAttributesList();
                var actualTrace = traceResourceClient.getById(opikTraceIdOf(otelSpan), workspaceName, okApikey);
                assertThat(actualTrace.feedbackScores())
                        .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                                .withIgnoredFields(TraceAssertions.IGNORED_FIELDS_SCORES)
                                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                                .build())
                        .containsExactly(FeedbackScore.builder()
                                .name(evaluation.getFirst().getValue().getStringValue())
                                .value(BigDecimal.valueOf(evaluation.getLast().getValue().getDoubleValue()))
                                .source(ScoreSource.SDK)
                                .build());
            });
        }

        @Test
        @DisplayName("of two root spans of one trace in a batch, the first becomes the trace and scores it, the second keeps its score")
        void genAiEvaluationOfASecondRootSpanStaysSpanFeedbackScore() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            var firstStartMs = System.currentTimeMillis() - 2_000;
            var first = withEvaluation(topLevelSpan(otelTraceId, firstStartMs));
            var second = withEvaluation(topLevelSpan(otelTraceId, firstStartMs + 1_000));
            sendBatch(Entity.entity(exportRequest(List.of(first, second)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(first);
            var actualTrace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertFeedbackScores(actualTrace.feedbackScores(), List.of(expectedScoreOf(first)));
            // Span ids derive from the trace's start, not the span's
            var secondSpanId = OpenTelemetryMapper.convertOtelIdToUUIDv7(second.getSpanId().toByteArray(),
                    firstStartMs);
            var actualSecond = spanResourceClient.getById(secondSpanId, workspaceName, okApikey);
            assertFeedbackScores(actualSecond.feedbackScores(), List.of(expectedScoreOf(second)));
        }

        @Test
        @DisplayName("a root span joining an existing trace through opik.trace_id keeps its score, the trace isn't scored")
        void genAiEvaluationOfARootSpanWithOpikTraceIdStaysSpanFeedbackScore() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var existingTrace = Trace.builder()
                    .id(UUID_V7_GENERATOR.generate())
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectName(projectName)
                    .startTime(Instant.now().minus(Duration.ofSeconds(5)))
                    .build();
            traceResourceClient.createTrace(existingTrace, okApikey, workspaceName);
            var otelSpan = withEvaluation(topLevelSpan(List.of(
                    stringAttribute("opik.trace_id", existingTrace.id().toString()))));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var actualTrace = traceResourceClient.getById(existingTrace.id(), workspaceName, okApikey);
            assertThat(actualTrace.feedbackScores()).isNull();
            var actualSpans = spanResourceClient.getByTraceIdAndProject(existingTrace.id(), projectName,
                    workspaceName, okApikey).content();
            assertThat(actualSpans).hasSize(1);
            assertFeedbackScores(actualSpans.getFirst().feedbackScores(), List.of(expectedScoreOf(otelSpan)));
        }

        private Span withEvaluation(Span otelSpan) {
            return otelSpan.toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", RandomStringUtils.secure().nextAlphanumeric(10)),
                            doubleAttribute("gen_ai.evaluation.score.value",
                                    RandomUtils.secure().randomInt(0, 1_000) / 1_000.0))))
                    .build();
        }

        /** The feedback score of the span's one evaluation event. */
        private FeedbackScore expectedScoreOf(Span otelSpan) {
            var evaluation = otelSpan.getEvents(0).getAttributesList();
            return FeedbackScore.builder()
                    .name(evaluation.getFirst().getValue().getStringValue())
                    .value(BigDecimal.valueOf(evaluation.getLast().getValue().getDoubleValue()))
                    .source(ScoreSource.SDK)
                    .build();
        }

        private void assertFeedbackScores(List<FeedbackScore> actual, List<FeedbackScore> expected) {
            assertThat(actual)
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withIgnoredFields(TraceAssertions.IGNORED_FIELDS_SCORES)
                            .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                            .build())
                    .containsExactlyElementsOf(expected);
        }

        @Test
        @DisplayName("a GenAI evaluation of a child span stays a feedback score on that span")
        void genAiEvaluationOfChildSpanStaysSpanFeedbackScore() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            var value = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            var rootAndChild = rootAndChild();
            var root = rootAndChild.getFirst();
            var child = rootAndChild.getLast().toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", value))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(root, child)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(root);
            var expectedRoot = withAssertionTimes(expectedTopLevelSpan(root, opikTraceId), beforeExport).build();
            var expectedChild = withAssertionTimes(expectedTopLevelSpan(child, opikTraceId), beforeExport)
                    // Span ids derive from the trace's start, not the span's
                    .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(child.getSpanId().toByteArray(),
                            Duration.ofNanos(root.getStartTimeUnixNano()).toMillis()))
                    .parentSpanId(expectedRoot.id())
                    .metadata(withOtelIds(rawEventsMetadata(child.getEventsList()), child))
                    .feedbackScores(List.of(FeedbackScore.builder()
                            .name(name)
                            .value(BigDecimal.valueOf(value))
                            .source(ScoreSource.SDK)
                            .build()))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            // The endpoint returns the highest id first
            var expectedSpans = Stream.of(expectedChild, expectedRoot)
                    .sorted(Comparator.comparing(com.comet.opik.api.Span::id).reversed())
                    .toList();
            SpanAssertions.assertSpan(actualSpans, expectedSpans, USER);
            assertTrace(workspaceName, okApikey, expectedTraceOf(expectedRoot, null));
        }

        @Test
        @DisplayName("an export from a caller denied TRACE_SPAN_THREAD_ANNOTATE stores its spans without the scores")
        void genAiEvaluationsOfACallerDeniedAnnotateMakeNoScores() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), okApikey, workspaceName,
                    WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE.getValue());

            assertSpansStoredWithoutScores(workspaceName);
        }

        @Test
        @DisplayName("an export whose TRACE_SPAN_THREAD_ANNOTATE check fails stores its spans without the scores")
        void genAiEvaluationsWhoseAnnotateCheckFailsMakeNoScores() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(okApikey))
                    .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                    .withRequestBody(matchingJsonPath("$.requiredPermissions[?(@ == '%s')]"
                            .formatted(WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE.getValue())))
                    .willReturn(serverError()));

            assertSpansStoredWithoutScores(workspaceName);
        }

        @Test
        @DisplayName("an export without scores doesn't check TRACE_SPAN_THREAD_ANNOTATE")
        void exportWithoutScoresDoesNotCheckAnnotate() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            // An evaluation with a name but no value makes no score
            var otelSpan = topLevelSpan(List.of()).toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", RandomStringUtils.secure().nextAlphanumeric(10)))))
                    .build();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            wireMock.server().verify(0, postRequestedFor(urlPathEqualTo("/opik/auth"))
                    .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                    .withRequestBody(matchingJsonPath("$.requiredPermissions[?(@ == '%s')]"
                            .formatted(WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE.getValue()))));
        }

        /** Exports a root and a child span, each with an evaluation, and asserts they're stored with no score. */
        private void assertSpansStoredWithoutScores(String workspaceName) {
            var projectName = "project-" + UUID.randomUUID();
            var rootAndChild = rootAndChild().stream()
                    .map(otelSpan -> otelSpan.toBuilder()
                            .addEvents(event("gen_ai.evaluation.result", List.of(
                                    attribute("gen_ai.evaluation.name",
                                            RandomStringUtils.secure().nextAlphanumeric(10)),
                                    doubleAttribute("gen_ai.evaluation.score.value",
                                            RandomUtils.secure().randomInt(0, 1_000) / 1_000.0))))
                            .build())
                    .toList();
            var root = rootAndChild.getFirst();
            var child = rootAndChild.getLast();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(rootAndChild).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(root);
            var expectedRoot = withAssertionTimes(expectedTopLevelSpan(root, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(root.getEventsList()), root))
                    .build();
            var expectedChild = withAssertionTimes(expectedTopLevelSpan(child, opikTraceId), beforeExport)
                    // Span ids derive from the trace's start, not the span's
                    .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(child.getSpanId().toByteArray(),
                            Duration.ofNanos(root.getStartTimeUnixNano()).toMillis()))
                    .parentSpanId(expectedRoot.id())
                    .metadata(withOtelIds(rawEventsMetadata(child.getEventsList()), child))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            // The endpoint returns the highest id first
            var expectedSpans = Stream.of(expectedChild, expectedRoot)
                    .sorted(Comparator.comparing(com.comet.opik.api.Span::id).reversed())
                    .toList();
            SpanAssertions.assertSpan(actualSpans, expectedSpans, USER);
            assertTrace(workspaceName, okApikey, expectedTraceOf(expectedRoot, null));
        }

        Stream<Arguments> genAiEvaluationWithoutScoreIsKeptRaw() {
            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            var label = RandomStringUtils.secure().nextAlphanumeric(10);
            return Stream.of(
                    arguments("a label without a value", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            attribute("gen_ai.evaluation.score.label", label))),
                    arguments("a value without a name", List.of(
                            doubleAttribute("gen_ai.evaluation.score.value", RandomUtils.secure().randomDouble(0, 1)))),
                    arguments("a value that is not a number", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            attribute("gen_ai.evaluation.score.value", label))),
                    arguments("a NaN value", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", Double.NaN))),
                    arguments("an infinite value", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", Double.POSITIVE_INFINITY))),
                    arguments("a value out of the feedback score range", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", 1e12))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("a GenAI evaluation event that can't be a feedback score stays in the raw span events")
        void genAiEvaluationWithoutScoreIsKeptRaw(String description, List<KeyValue> attributes) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var evaluation = event("gen_ai.evaluation.result", attributes);
            var otelSpan = topLevelSpan(List.of()).toBuilder().addEvents(evaluation).build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(List.of(evaluation)), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
            // A top-level span's score would go to its trace, so the trace has none either
            assertTrace(workspaceName, okApikey, expectedTraceOf(expectedSpan, null));
        }

        @Test
        @DisplayName("a gen_ai.client.inference.operation.details event maps into the input and output like the span attributes, which win")
        void genAiOperationDetailsEventMapsToInputAndOutput() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var inputText = RandomStringUtils.secure().nextAlphanumeric(20);
            var outputText = RandomStringUtils.secure().nextAlphanumeric(20);
            var instructions = RandomStringUtils.secure().nextAlphanumeric(20);
            var toolName = RandomStringUtils.secure().nextAlphanumeric(10);
            var spanModel = RandomStringUtils.secure().nextAlphanumeric(10);
            var eventModel = RandomStringUtils.secure().nextAlphanumeric(10);
            var inputMessages = List.of(Map.of("role", "user", "parts",
                    List.of(Map.of("type", "text", "content", inputText))));
            var outputMessages = List.of(Map.of("role", "assistant", "finish_reason", "stop", "parts",
                    List.of(Map.of("type", "text", "content", outputText))));
            var toolDefinitions = List.of(Map.of("type", "function", "name", toolName));

            var otelSpan = topLevelSpan(List.of(attribute("gen_ai.request.model", spanModel))).toBuilder()
                    .addEvents(event("gen_ai.client.inference.operation.details", List.of(
                            attribute("gen_ai.operation.name", "chat"),
                            attribute("gen_ai.request.model", eventModel),
                            attribute("gen_ai.input.messages", JsonUtils.writeValueAsString(inputMessages)),
                            attribute("gen_ai.output.messages", JsonUtils.writeValueAsString(outputMessages)),
                            attribute("gen_ai.system_instructions", instructions),
                            attribute("gen_ai.tool.definitions", JsonUtils.writeValueAsString(toolDefinitions)))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .type(SpanType.llm)
                    .model(spanModel)
                    .input(JsonUtils.getMapper().valueToTree(Map.of(
                            "messages", inputMessages,
                            "gen_ai.system_instructions", instructions)))
                    .output(JsonUtils.getMapper().valueToTree(Map.of("messages", outputMessages)))
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of(
                            "gen_ai.operation.name", "chat",
                            "definitions", toolDefinitions,
                            "opentelemetry.events", rawEventsWithoutContent(otelSpan.getEventsList()))), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("the messages of several gen_ai.client.inference.operation.details events are all kept, in event order")
        void genAiOperationDetailsEventsKeepAllMessages() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var firstInput = textMessages("user");
            var firstOutput = textMessages("assistant");
            var lastInput = textMessages("user");
            var lastOutput = textMessages("assistant");
            var otelSpan = topLevelSpan(List.of()).toBuilder()
                    .addEvents(event("gen_ai.client.inference.operation.details", List.of(
                            attribute("gen_ai.input.messages", JsonUtils.writeValueAsString(firstInput)),
                            attribute("gen_ai.output.messages", JsonUtils.writeValueAsString(firstOutput)))))
                    .addEvents(event("gen_ai.client.inference.operation.details", List.of(
                            attribute("gen_ai.input.messages", JsonUtils.writeValueAsString(lastInput)),
                            attribute("gen_ai.output.messages", JsonUtils.writeValueAsString(lastOutput)))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .type(SpanType.llm)
                    .input(JsonUtils.getMapper().valueToTree(Map.of("messages",
                            Stream.concat(firstInput.stream(), lastInput.stream()).toList())))
                    .output(JsonUtils.getMapper().valueToTree(Map.of("messages",
                            Stream.concat(firstOutput.stream(), lastOutput.stream()).toList())))
                    .metadata(withOtelIds(asStoredJson(Map.of("opentelemetry.events",
                            rawEventsWithoutContent(otelSpan.getEventsList()))), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("a non-numeric gen_ai.usage.* attribute on a gen_ai.client.inference.operation.details event doesn't reject the export")
        void genAiOperationDetailsEventWithNonNumericUsageIsAccepted() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var inputMessages = textMessages("user");
            var otelSpan = topLevelSpan(List.of()).toBuilder()
                    .addEvents(event("gen_ai.client.inference.operation.details", List.of(
                            attribute("gen_ai.input.messages", JsonUtils.writeValueAsString(inputMessages)),
                            attribute("gen_ai.usage.unit", "tokens"))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .type(SpanType.llm)
                    .input(JsonUtils.getMapper().valueToTree(Map.of("messages", inputMessages)))
                    .metadata(withOtelIds(asStoredJson(Map.of("opentelemetry.events",
                            rawEventsWithoutContent(otelSpan.getEventsList()))), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("the span's gen_ai.operation.name and gen_ai.conversation.id win over a gen_ai.client.inference.operation.details event's")
        void spanAttributesWinOverGenAiOperationDetailsEvent() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var spanConversationId = RandomStringUtils.secure().nextAlphanumeric(20);
            var inputMessages = textMessages("user");
            var otelSpan = topLevelSpan(List.of(
                    attribute("gen_ai.operation.name", "invoke_agent"),
                    attribute("gen_ai.conversation.id", spanConversationId))).toBuilder()
                    .addEvents(event("gen_ai.client.inference.operation.details", List.of(
                            attribute("gen_ai.operation.name", "chat"),
                            attribute("gen_ai.conversation.id", RandomStringUtils.secure().nextAlphanumeric(20)),
                            attribute("gen_ai.input.messages", JsonUtils.writeValueAsString(inputMessages)))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .type(SpanType.general)
                    .input(JsonUtils.getMapper().valueToTree(Map.of("messages", inputMessages)))
                    .metadata(withOtelIds(JsonUtils.valueToTree(Map.of(
                            "gen_ai.operation.name", "invoke_agent",
                            "thread_id", spanConversationId,
                            "opentelemetry.events", rawEventsWithoutContent(otelSpan.getEventsList()))), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("the evaluation of a root span in a workspace allowed the wider id window is stored with its trace")
        void genAiEvaluationOfABypassWorkspaceSpan() {
            String workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, BYPASS_WORKSPACE_ID, USER);
            var projectName = "project-" + UUID.randomUUID();

            var name = RandomStringUtils.secure().nextAlphanumeric(10);
            var value = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
            // Beyond the default window, within the bypass one
            var startTime = Instant.now().plus(Duration.ofDays(2));
            var otelSpan = topLevelSpan(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()),
                    startTime.toEpochMilli()).toBuilder()
                    .addEvents(event("gen_ai.evaluation.result", List.of(
                            attribute("gen_ai.evaluation.name", name),
                            doubleAttribute("gen_ai.evaluation.score.value", value))))
                    .build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, apiKey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(otelSpan.getEventsList()), otelSpan))
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    apiKey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
            assertTrace(workspaceName, apiKey, expectedTraceOf(expectedSpan, List.of(FeedbackScore.builder()
                    .name(name)
                    .value(BigDecimal.valueOf(value))
                    .source(ScoreSource.SDK)
                    .build())));
        }

        private List<Map<String, Object>> textMessages(String role) {
            return List.of(Map.of("role", role, "parts",
                    List.of(Map.of("type", "text", "content", RandomStringUtils.secure().nextAlphanumeric(20)))));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"gen_ai.client.inference.exception", "gen_ai.client.operation.exception",
                "gen_ai.client.embeddings.exception", "gen_ai.client.invoke_agent.exception",
                "gen_ai.execute_tool.exception", "gen_ai.client.fetch_response.exception",
                "gen_ai.invoke_agent.exception"})
        @DisplayName("a GenAI exception event sets the span error info, the last exception event wins")
        void genAiExceptionEventSetsErrorInfo(String eventName) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var exceptionType = RandomStringUtils.secure().nextAlphanumeric(10);
            var message = RandomStringUtils.secure().nextAlphanumeric(20);
            var stacktrace = RandomStringUtils.secure().nextAlphanumeric(50);
            var events = List.of(
                    event("exception", List.of(
                            attribute("exception.type", RandomStringUtils.secure().nextAlphanumeric(10)),
                            attribute("exception.message", RandomStringUtils.secure().nextAlphanumeric(20)))),
                    event(eventName, List.of(
                            attribute("exception.type", exceptionType),
                            attribute("exception.message", message),
                            attribute("exception.stacktrace", stacktrace))));
            var otelSpan = topLevelSpan(List.of()).toBuilder().addAllEvents(events).build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(events), otelSpan))
                    .errorInfo(ErrorInfo.builder()
                            .exceptionType(exceptionType)
                            .message(message)
                            .traceback(stacktrace)
                            .build())
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("an exception event with a stacktrace wins over a later one without")
        void exceptionEventWithStacktraceWinsOverLaterOneWithout() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var exceptionType = RandomStringUtils.secure().nextAlphanumeric(10);
            var message = RandomStringUtils.secure().nextAlphanumeric(20);
            var stacktrace = RandomStringUtils.secure().nextAlphanumeric(50);
            var events = List.of(
                    event("exception", List.of(
                            attribute("exception.type", exceptionType),
                            attribute("exception.message", message),
                            attribute("exception.stacktrace", stacktrace))),
                    event("gen_ai.client.inference.exception", List.of(
                            attribute("error.type", RandomStringUtils.secure().nextAlphanumeric(10)),
                            attribute("exception.message", RandomStringUtils.secure().nextAlphanumeric(20)))));
            var otelSpan = topLevelSpan(List.of()).toBuilder().addAllEvents(events).build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(events), otelSpan))
                    .errorInfo(ErrorInfo.builder()
                            .exceptionType(exceptionType)
                            .message(message)
                            .traceback(stacktrace)
                            .build())
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        @Test
        @DisplayName("a GenAI exception event without exception.type takes its type from error.type")
        void genAiExceptionEventTakesTypeFromErrorType() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var errorType = RandomStringUtils.secure().nextAlphanumeric(10);
            var message = RandomStringUtils.secure().nextAlphanumeric(20);
            var events = List.of(event("gen_ai.client.inference.exception", List.of(
                    attribute("error.type", errorType),
                    attribute("exception.message", message))));
            var otelSpan = topLevelSpan(List.of()).toBuilder().addAllEvents(events).build();
            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpan = withAssertionTimes(expectedTopLevelSpan(otelSpan, opikTraceId), beforeExport)
                    .metadata(withOtelIds(rawEventsMetadata(events), otelSpan))
                    .errorInfo(ErrorInfo.builder()
                            .exceptionType(errorType)
                            .message(message)
                            .traceback(message)
                            .build())
                    .build();

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            SpanAssertions.assertSpan(actualSpans, List.of(expectedSpan), USER);
        }

        private com.comet.opik.api.Span.SpanBuilder withAssertionTimes(com.comet.opik.api.Span span,
                Instant beforeExport) {
            return span.toBuilder()
                    .createdAt(beforeExport)
                    .lastUpdatedAt(beforeExport)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(span.startTime(),
                            span.endTime()));
        }

        private Trace expectedTraceOf(com.comet.opik.api.Span rootSpan, List<FeedbackScore> feedbackScores) {
            return Trace.builder()
                    .id(rootSpan.traceId())
                    .name(rootSpan.name())
                    .startTime(rootSpan.startTime())
                    .endTime(rootSpan.endTime())
                    .duration(rootSpan.duration())
                    .input(rootSpan.input())
                    .output(rootSpan.output())
                    .metadata(withoutOtelSpanId(rootSpan.metadata()))
                    .tags(rootSpan.tags())
                    .errorInfo(rootSpan.errorInfo())
                    .source(Source.SDK)
                    .environment(rootSpan.environment())
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .createdAt(rootSpan.createdAt())
                    .lastUpdatedAt(rootSpan.lastUpdatedAt())
                    .feedbackScores(feedbackScores)
                    .build();
        }

        private void assertTrace(String workspaceName, String apiKey, Trace expectedTrace) {
            var actualTrace = traceResourceClient.getById(expectedTrace.id(), workspaceName, apiKey);
            TraceAssertions.assertTraces(List.of(actualTrace), List.of(expectedTrace), USER);
        }

        private Span.Event event(String name, List<KeyValue> attributes) {
            return Span.Event.newBuilder()
                    .setName(name)
                    .setTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAllAttributes(attributes)
                    .build();
        }

        private KeyValue doubleAttribute(String key, double value) {
            return KeyValue.newBuilder()
                    .setKey(key)
                    .setValue(AnyValue.newBuilder().setDoubleValue(value))
                    .build();
        }

        /**
         * The span metadata holding the given events as stored raw.
         */
        private JsonNode rawEventsMetadata(List<Span.Event> events) {
            return asStoredJson(Map.of("opentelemetry.events", rawEvents(events)));
        }

        /**
         * The value as the stored JSON reads back: integers as the narrowest number, NaN and infinities as strings.
         */
        private JsonNode asStoredJson(Object value) {
            return JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(value));
        }

        /**
         * The given operation details events as stored raw: without the captured content, which becomes the input
         * and output.
         */
        private List<Map<String, Object>> rawEventsWithoutContent(List<Span.Event> events) {
            var contentKeys = Set.of("gen_ai.input.messages", "gen_ai.output.messages", "gen_ai.system_instructions",
                    "gen_ai.tool.definitions");
            return rawEvents(events.stream()
                    .map(event -> event.toBuilder()
                            .clearAttributes()
                            .addAllAttributes(event.getAttributesList().stream()
                                    .filter(attribute -> !contentKeys.contains(attribute.getKey()))
                                    .toList())
                            .build())
                    .toList());
        }

        /**
         * The given events as stored raw: name, time and the string, integer and double attributes. An event without
         * attributes has no attributes key.
         */
        private List<Map<String, Object>> rawEvents(List<Span.Event> events) {
            return events.stream()
                    .map(event -> {
                        var attributes = new HashMap<String, Object>();
                        event.getAttributesList().forEach(attribute -> attributes.put(attribute.getKey(),
                                switch (attribute.getValue().getValueCase()) {
                                    case DOUBLE_VALUE -> attribute.getValue().getDoubleValue();
                                    case INT_VALUE -> attribute.getValue().getIntValue();
                                    case STRING_VALUE, BOOL_VALUE, ARRAY_VALUE, KVLIST_VALUE, BYTES_VALUE,
                                            STRING_VALUE_STRINDEX, VALUE_NOT_SET ->
                                        attribute.getValue().getStringValue();
                                }));
                        return attributes.isEmpty()
                                ? Map.<String, Object>of("name", event.getName(),
                                        "time_unix_nano", event.getTimeUnixNano())
                                : Map.<String, Object>of("name", event.getName(),
                                        "time_unix_nano", event.getTimeUnixNano(), "attributes", attributes);
                    })
                    .toList();
        }

        enum MappedField {
            INPUT,
            OUTPUT,
            METADATA
        }

        Stream<Arguments> genAiAttributeMapsToSpanField() {
            var documents = "[{\"id\":\"%s\",\"score\":%s}]".formatted(RandomStringUtils.secure().nextAlphanumeric(8),
                    RandomUtils.secure().randomDouble(0, 1));
            return Stream.of(
                    // Legacy content attributes keep landing in the input.
                    genAiStringCase("gen_ai.prompt", MappedField.INPUT),
                    genAiStringCase("gen_ai.prompt.0.content", MappedField.INPUT),
                    genAiStringCase("gen_ai.prompt.variables", MappedField.INPUT),
                    genAiStringCase("gen_ai.retrieval.query.text", MappedField.INPUT),
                    genAiStringCase("gen_ai.memory.query.text", MappedField.INPUT),
                    genAiCase("gen_ai.retrieval.documents", AnyValue.newBuilder().setStringValue(documents).build(),
                            JsonUtils.getJsonNodeFromString(documents), MappedField.OUTPUT),
                    genAiCase("gen_ai.memory.records", AnyValue.newBuilder().setStringValue(documents).build(),
                            JsonUtils.getJsonNodeFromString(documents), MappedField.OUTPUT),
                    genAiStringCase("gen_ai.prompt.name", MappedField.METADATA),
                    genAiStringCase("gen_ai.prompt.version", MappedField.METADATA),
                    genAiIntCase("gen_ai.retrieval.top_k"),
                    genAiStringCase("gen_ai.memory.store.id", MappedField.METADATA),
                    genAiStringCase("gen_ai.memory.record.id", MappedField.METADATA),
                    genAiIntCase("gen_ai.memory.record.count"),
                    genAiStringCase("gen_ai.input.messages_ref", MappedField.METADATA),
                    genAiStringCase("gen_ai.output.messages_ref", MappedField.METADATA),
                    genAiStringCase("gen_ai.system_instructions_ref", MappedField.METADATA),
                    genAiStringCase("gen_ai.tool.definitions_ref", MappedField.METADATA),
                    genAiStringCase("gen_ai.skill.name", MappedField.METADATA),
                    genAiStringCase("gen_ai.skill.description", MappedField.METADATA),
                    genAiStringCase("gen_ai.skill.source.uri", MappedField.METADATA),
                    genAiStringCase("gen_ai.skill.resource.name", MappedField.METADATA),
                    genAiStringCase("gen_ai.transfer.mode", MappedField.METADATA),
                    genAiStringCase("gen_ai.transfer.target.name", MappedField.METADATA),
                    genAiStringCase("gen_ai.main_agent.id", MappedField.METADATA),
                    genAiStringCase("gen_ai.main_agent.name", MappedField.METADATA),
                    genAiStringCase("gen_ai.main_agent.description", MappedField.METADATA),
                    genAiStringCase("gen_ai.realtime_session.id", MappedField.METADATA),
                    genAiStringCase("gen_ai.data_source.id", MappedField.METADATA),
                    genAiStringCase("gen_ai.output.type", MappedField.METADATA),
                    genAiIntCase("gen_ai.embeddings.dimension.count"),
                    genAiStringCase("gen_ai.token.modality", MappedField.METADATA),
                    genAiCase("gen_ai.conversation.compacted", AnyValue.newBuilder().setBoolValue(true).build(),
                            JsonUtils.getMapper().valueToTree(true), MappedField.METADATA),
                    genAiDoubleCase("gen_ai.request.temperature"),
                    genAiIntCase("gen_ai.request.max_tokens"),
                    genAiIntCase("gen_ai.request.choice.count"),
                    genAiDoubleCase("gen_ai.request.top_p"),
                    genAiIntCase("gen_ai.request.top_k"),
                    genAiStringArrayCase("gen_ai.request.stop_sequences"),
                    genAiDoubleCase("gen_ai.request.frequency_penalty"),
                    genAiDoubleCase("gen_ai.request.presence_penalty"),
                    genAiStringArrayCase("gen_ai.request.encoding_formats"),
                    genAiIntCase("gen_ai.request.seed"),
                    genAiCase("gen_ai.request.stream", AnyValue.newBuilder().setBoolValue(true).build(),
                            JsonUtils.getMapper().valueToTree(true), MappedField.METADATA),
                    genAiStringCase("gen_ai.request.reasoning.level", MappedField.METADATA),
                    genAiStringCase("gen_ai.request.previous_response.id", MappedField.METADATA),
                    genAiStringCase("gen_ai.request.stream_cursor", MappedField.METADATA),
                    genAiStringCase("gen_ai.request.service_tier", MappedField.METADATA),
                    genAiStringCase("gen_ai.response", MappedField.METADATA),
                    genAiStringArrayCase("gen_ai.response.finish_reasons"),
                    genAiStringCase("gen_ai.response.status", MappedField.METADATA),
                    genAiStringCase("gen_ai.response.service_tier", MappedField.METADATA));
        }

        private Arguments genAiCase(String key, AnyValue value, JsonNode expectedValue, MappedField field) {
            return arguments(key, value, expectedValue, field);
        }

        private Arguments genAiStringCase(String key, MappedField field) {
            var value = RandomStringUtils.secure().nextAlphanumeric(20);
            return genAiCase(key, AnyValue.newBuilder().setStringValue(value).build(),
                    JsonUtils.getMapper().valueToTree(value), field);
        }

        private Arguments genAiIntCase(String key) {
            var value = RandomUtils.secure().randomInt(1, 10_000);
            return genAiCase(key, AnyValue.newBuilder().setIntValue(value).build(),
                    JsonUtils.getMapper().valueToTree(value), MappedField.METADATA);
        }

        private Arguments genAiDoubleCase(String key) {
            var value = RandomUtils.secure().randomDouble(0, 2);
            return genAiCase(key, AnyValue.newBuilder().setDoubleValue(value).build(),
                    JsonUtils.getMapper().valueToTree(value), MappedField.METADATA);
        }

        private Arguments genAiStringArrayCase(String key) {
            var values = List.of(RandomStringUtils.secure().nextAlphanumeric(10),
                    RandomStringUtils.secure().nextAlphanumeric(10));
            var array = ArrayValue.newBuilder()
                    .addAllValues(values.stream().map(value -> AnyValue.newBuilder().setStringValue(value).build())
                            .toList())
                    .build();
            return genAiCase(key, AnyValue.newBuilder().setArrayValue(array).build(),
                    JsonUtils.getMapper().valueToTree(values), MappedField.METADATA);
        }

        @ParameterizedTest(name = "{0} goes to the span {3}")
        @MethodSource
        @DisplayName("each GenAI semantic-convention attribute is stored in its span field, under its full key")
        void genAiAttributeMapsToSpanField(String key, AnyValue value, JsonNode expectedValue, MappedField field) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-" + UUID.randomUUID();

            var otelSpan = topLevelSpan(List.of(KeyValue.newBuilder().setKey(key).setValue(value).build()));
            sendBatch(Entity.entity(exportRequest(List.of(otelSpan)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedNode = JsonUtils.createObjectNode().set(key, expectedValue);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var expectedSpanBuilder = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder();
            var expectedSpan = switch (field) {
                case INPUT -> expectedSpanBuilder.input(expectedNode).build();
                case OUTPUT -> expectedSpanBuilder.output(expectedNode).build();
                case METADATA -> expectedSpanBuilder.metadata(withOtelIds(expectedNode, otelSpan)).build();
            };

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        Stream<Arguments> textThatStartsLikeJsonIsStoredWhole() {
            var quote = "\"To be, or not to be\" is the opening line of Hamlet's soliloquy.";
            var citations = "[1] According to the report, revenue grew by 12%. [2] Costs fell.";
            var jsonLines = "{\"name\":\"search\"}\n{\"name\":\"fetch\"}";
            return Stream.of(
                    arguments(quote, quote),
                    arguments(citations, citations),
                    arguments(jsonLines, jsonLines),
                    arguments("\"12 people attended.\"", "12 people attended."));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("a text that only starts with a JSON value is stored whole in the trace and the span")
        void textThatStartsLikeJsonIsStoredWhole(String sentText, String storedText) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-%s".formatted(UUID.randomUUID());
            var value = AnyValue.newBuilder().setStringValue(sentText).build();
            var otelSpan = topLevelSpan(List.of(
                    KeyValue.newBuilder().setKey("input.value").setValue(value).build(),
                    KeyValue.newBuilder().setKey("output.value").setValue(value).build()));

            sendProtobufTraces(List.of(otelSpan), projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedNode = JsonUtils.createObjectNode().put("value", storedText);
            var opikTraceId = opikTraceIdOf(otelSpan);
            var trace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(trace.input()).isEqualTo(expectedNode);
            assertThat(trace.output()).isEqualTo(expectedNode);

            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .input(expectedNode)
                    .output(expectedNode)
                    .build();
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        @Test
        @DisplayName("metadata and tags that only start with a JSON value are stored whole in the trace and the span")
        void metadataAndTagsThatStartLikeJsonAreStoredWhole() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-%s".formatted(UUID.randomUUID());
            var metadata = "{\"team\":\"search\"}\n{\"team\":\"billing\"}";
            var otelSpan = topLevelSpan(List.of(
                    KeyValue.newBuilder().setKey("opik.metadata")
                            .setValue(AnyValue.newBuilder().setStringValue(metadata)).build(),
                    KeyValue.newBuilder().setKey("opik.tags")
                            .setValue(AnyValue.newBuilder().setStringValue("[1], checkout, [2]")).build()));

            sendProtobufTraces(List.of(otelSpan), projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedMetadata = JsonUtils.createObjectNode().put("opik.metadata", metadata);
            var expectedTags = Set.of("[1]", "checkout", "[2]");
            var opikTraceId = opikTraceIdOf(otelSpan);
            var trace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(trace.metadata()).isEqualTo(withOtelTraceId(expectedMetadata, otelSpan));
            assertThat(trace.tags()).isEqualTo(expectedTags);

            var expectedSpan = expectedTopLevelSpan(otelSpan, opikTraceId).toBuilder()
                    .metadata(withOtelIds(expectedMetadata, otelSpan))
                    .tags(expectedTags)
                    .build();
            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey).content();
            assertThat(actualSpans)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                    .containsExactly(expectedSpan);
        }

        private Span topLevelSpan(List<KeyValue> attributes) {
            return topLevelSpan(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()),
                    System.currentTimeMillis() - 1_000).toBuilder()
                    .addAllAttributes(attributes)
                    .build();
        }

        private com.comet.opik.api.Span expectedTopLevelSpan(Span otelSpan, UUID opikTraceId) {
            var startTime = Instant.ofEpochMilli(Duration.ofNanos(otelSpan.getStartTimeUnixNano()).toMillis());
            return com.comet.opik.api.Span.builder()
                    .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpan.getSpanId().toByteArray(),
                            startTime.toEpochMilli()))
                    .traceId(opikTraceId)
                    .name(otelSpan.getName())
                    .type(SpanType.general)
                    .source(Source.SDK)
                    .startTime(startTime)
                    .endTime(Instant.ofEpochMilli(Duration.ofNanos(otelSpan.getEndTimeUnixNano()).toMillis()))
                    .metadata(withOtelIds(null, otelSpan))
                    .environment("")
                    .build();
        }

        @Test
        @DisplayName("a nested metadata object is filtered with the dotted key")
        void nestedMetadataIsFilteredWithDottedKey() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var serviceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var matching = rootAndChild(nestedServiceAttribute(serviceName)).getFirst();
            var other = rootAndChild(nestedServiceAttribute(RandomStringUtils.secure().nextAlphanumeric(10)))
                    .getFirst();

            var beforeExport = Instant.now();
            sendBatch(Entity.entity(exportRequest(List.of(matching, other)).toByteArray(), "application/x-protobuf"),
                    "application/x-protobuf", projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedMetadata = JsonUtils.createObjectNode();
            expectedMetadata.set("service", JsonUtils.createObjectNode().put("name", serviceName));
            var actualSpans = spanResourceClient.findSpans(workspaceName, okApikey, projectName, null, 1, 10, null,
                    null, List.of(metadataFilter("service.name", serviceName)), null, null).content();

            SpanAssertions.assertSpan(actualSpans,
                    List.of(expectedFilteredSpan(matching, expectedMetadata, beforeExport)), USER);
        }

        @Test
        @DisplayName("a resource attribute key containing a dot is stored as it is and filtered with the bracket key")
        void dottedResourceAttributeIsFilteredWithBracketKey() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var projectName = "project-" + UUID.randomUUID();
            var serviceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var matching = rootAndChild().getFirst();
            var other = rootAndChild().getFirst();
            var request = ExportTraceServiceRequest.newBuilder()
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder().addAttributes(attribute("service.name", serviceName)))
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(matching)))
                    .addResourceSpans(ResourceSpans.newBuilder()
                            .setResource(Resource.newBuilder().addAttributes(
                                    attribute("service.name", RandomStringUtils.secure().nextAlphanumeric(10))))
                            .addScopeSpans(ScopeSpans.newBuilder().addSpans(other)))
                    .build();

            var beforeExport = Instant.now();
            sendBatch(Entity.entity(request.toByteArray(), "application/x-protobuf"), "application/x-protobuf",
                    projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedMetadata = JsonUtils.createObjectNode().put("service.name", serviceName);
            var actualSpans = spanResourceClient.findSpans(workspaceName, okApikey, projectName, null, 1, 10, null,
                    null, List.of(metadataFilter("['service.name']", serviceName)), null, null).content();

            SpanAssertions.assertSpan(actualSpans,
                    List.of(expectedFilteredSpan(matching, expectedMetadata, beforeExport)), USER);
        }

        private KeyValue nestedServiceAttribute(String serviceName) {
            return KeyValue.newBuilder()
                    .setKey("opik.metadata.service")
                    .setValue(AnyValue.newBuilder().setKvlistValue(KeyValueList.newBuilder()
                            .addValues(attribute("name", serviceName))))
                    .build();
        }

        private com.comet.opik.api.Span expectedFilteredSpan(Span otelSpan, ObjectNode metadata,
                Instant beforeExport) {
            var mappedSpan = OpenTelemetryMapper.toOpikSpan(otelSpan,
                    OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceIdOf(otelSpan), null);
            return mappedSpan.toBuilder()
                    .metadata(withOtelIds(metadata, otelSpan))
                    .environment("")
                    .createdAt(beforeExport)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(mappedSpan.startTime(),
                            mappedSpan.endTime()))
                    .build();
        }

        private SpanFilter metadataFilter(String key, String value) {
            return SpanFilter.builder()
                    .field(SpanField.METADATA)
                    .operator(Operator.EQUAL)
                    .key(key)
                    .value(value)
                    .build();
        }

        private KeyValue projectNameAttribute(String projectName) {
            return attribute("opik.project_name", projectName);
        }

        private KeyValue attribute(String key, String value) {
            return KeyValue.newBuilder()
                    .setKey(key)
                    .setValue(AnyValue.newBuilder().setStringValue(value))
                    .build();
        }

        private List<Span> rootAndChild(KeyValue... attributes) {
            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            var root = Span.newBuilder()
                    .setName("root span")
                    .setTraceId(otelTraceId)
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAllAttributes(List.of(attributes))
                    .build();
            var child = Span.newBuilder()
                    .setName("child span")
                    .setTraceId(otelTraceId)
                    .setParentSpanId(root.getSpanId())
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .addAllAttributes(List.of(attributes))
                    .build();
            return List.of(root, child);
        }

        private UUID opikTraceIdOf(Span otelSpan) {
            return OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpan.getTraceId().toByteArray(),
                    Duration.ofNanos(otelSpan.getStartTimeUnixNano()).toMillis());
        }

        private com.comet.opik.api.Span.SpanPage assertSpansStoredInProject(List<Span> otelSpans, UUID opikTraceId,
                String projectName, String workspaceName) {
            return assertSpansStoredInProject(otelSpans, opikTraceId, projectName, workspaceName, "");
        }

        private com.comet.opik.api.Span.SpanPage assertSpansStoredInProject(List<Span> otelSpans, UUID opikTraceId,
                String projectName, String workspaceName, String environment) {
            return assertSpansStoredInProject(otelSpans, opikTraceId, projectName, workspaceName, environment, null);
        }

        private com.comet.opik.api.Span.SpanPage assertSpansStoredInProject(List<Span> otelSpans, UUID opikTraceId,
                String projectName, String workspaceName, String environment, ObjectNode resourceMetadata) {
            var expectedSpans = otelSpans.stream()
                    .map(otelSpan -> withResourceMetadata(
                            OpenTelemetryMapper.toOpikSpan(otelSpan,
                                    OpenTelemetryMapper.extractOpikIdAttributes(otelSpan), opikTraceId, null),
                            resourceMetadata)
                            .toBuilder()
                            .environment(environment)
                            .build())
                    .toList();

            var spans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName,
                    okApikey);
            assertThat(spans.content())
                    .usingRecursiveComparison()
                    .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSpans);
            assertThat(spans.content()).allSatisfy(span -> {
                assertThat(span.metadata() == null || !span.metadata().has("opik.project_name")).isTrue();
                assertThat(span.input() == null || !span.input().has("opik.environment")).isTrue();
            });
            return spans;
        }

        /** The resource attributes come first in the metadata, so the span's own metadata overrides them. */
        private com.comet.opik.api.Span withResourceMetadata(com.comet.opik.api.Span span,
                ObjectNode resourceMetadata) {
            if (resourceMetadata == null) {
                return span;
            }
            var metadata = resourceMetadata.deepCopy();
            if (span.metadata() != null) {
                metadata.setAll((ObjectNode) span.metadata());
            }
            return span.toBuilder().metadata(metadata).build();
        }

        private JsonNode withoutOtelSpanId(JsonNode rootSpanMetadata) {
            var expected = ((ObjectNode) rootSpanMetadata).deepCopy();
            expected.remove("otel.span_id");
            return expected;
        }

        private void assertTraceStoredInProject(List<Span> otelSpans, String projectName, String workspaceName) {
            assertTraceStoredInProject(otelSpans, projectName, workspaceName, "");
        }

        private void assertTraceStoredInProject(List<Span> otelSpans, String projectName, String workspaceName,
                String environment) {
            assertTraceStoredInProject(otelSpans, projectName, workspaceName, environment, null);
        }

        private void assertTraceStoredInProject(List<Span> otelSpans, String projectName, String workspaceName,
                String environment, ObjectNode resourceMetadata) {
            var opikTraceId = opikTraceIdOf(otelSpans.getFirst());
            var spans = assertSpansStoredInProject(otelSpans, opikTraceId, projectName, workspaceName, environment,
                    resourceMetadata);

            var expectedRoot = withResourceMetadata(
                    OpenTelemetryMapper.toOpikSpan(otelSpans.getFirst(),
                            OpenTelemetryMapper.extractOpikIdAttributes(otelSpans.getFirst()), opikTraceId, null),
                    resourceMetadata);
            var expectedTrace = Trace.builder()
                    .id(opikTraceId)
                    .name(expectedRoot.name())
                    .startTime(expectedRoot.startTime())
                    .endTime(expectedRoot.endTime())
                    .input(expectedRoot.input())
                    .output(expectedRoot.output())
                    .metadata(withoutOtelSpanId(expectedRoot.metadata()))
                    .tags(expectedRoot.tags())
                    .errorInfo(expectedRoot.errorInfo())
                    .source(Source.SDK)
                    .environment(environment)
                    .visibilityMode(VisibilityMode.DEFAULT)
                    .build();

            var trace = traceResourceClient.getById(opikTraceId, workspaceName, okApikey);
            assertThat(trace)
                    .usingRecursiveComparison()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expectedTrace);
            assertThat(trace.projectId()).isEqualTo(spans.content().getFirst().projectId());
        }

        @Test
        @DisplayName("two top-level spans with parent_span_id==trace_id share one trace")
        void twoTopLevelSpansWithParentSpanIdEqualsTraceId() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);

            var otelTraceId = UUID.randomUUID().toString().getBytes();
            var mcpSpanId = UUID.randomUUID().toString().getBytes();
            var llmSpanId = UUID.randomUUID().toString().getBytes();

            // MCP registration span: top-level, parent_span_id set to the trace id
            var mcpSpan = Span.newBuilder()
                    .setName("mcp_registration")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(mcpSpanId))
                    .setParentSpanId(ByteString.copyFrom(otelTraceId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            // LLM call span: top-level, parent_span_id set to the trace id
            var llmSpan = Span.newBuilder()
                    .setName("llm_request")
                    .setTraceId(ByteString.copyFrom(otelTraceId))
                    .setSpanId(ByteString.copyFrom(llmSpanId))
                    .setParentSpanId(ByteString.copyFrom(otelTraceId))
                    .setStartTimeUnixNano((System.currentTimeMillis() - 500) * 1_000_000L)
                    .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                    .build();

            var otelSpans = List.of(mcpSpan, llmSpan);

            var minTimestamp = otelSpans.stream().map(Span::getStartTimeUnixNano).min(Long::compareTo).orElseThrow();
            var minTimestampMs = Duration.ofNanos(minTimestamp).toMillis();
            var expectedOpikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, minTimestampMs);

            sendProtobufTraces(otelSpans, "Test Project", workspaceName, okApikey, true, null);

            // Exactly one trace must be created for both top-level spans
            Trace trace = traceResourceClient.getById(expectedOpikTraceId, workspaceName, okApikey);
            assertThat(trace.id()).isEqualTo(expectedOpikTraceId);

            // Both spans must persist under the same trace as top-level (parentSpanId == null)
            var generatedSpanPage = spanResourceClient.getByTraceIdAndProject(expectedOpikTraceId,
                    "Test Project", workspaceName, okApikey);
            assertThat(generatedSpanPage.size()).isEqualTo(2);

            var topSpans = generatedSpanPage.content().stream()
                    .filter(span -> span.parentSpanId() == null)
                    .toList();
            assertThat(topSpans).hasSize(2);
            assertThat(topSpans.stream().map(com.comet.opik.api.Span::name))
                    .containsExactlyInAnyOrder("mcp_registration", "llm_request");
            topSpans.forEach(span -> assertThat(span.traceId()).isEqualTo(expectedOpikTraceId));
        }

        private static final String PROJECT_MISMATCH_ERROR = "Project name and workspace name do not match the existing trace";

        @ParameterizedTest(name = "an error answering a protobuf request accepting {0} is a protobuf google.rpc.Status")
        @ValueSource(strings = {"application/x-protobuf", MediaType.WILDCARD})
        void errorAnsweringProtobufRequestIsProtobufStatus(String accept) throws InvalidProtocolBufferException {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var otelSpans = rootAndChild();
            var expectedStatus = Status.newBuilder()
                    .setMessage(PROJECT_MISMATCH_ERROR)
                    .build();

            try (var actualResponse = sendTraceToTwoProjects(otelSpans, workspaceName, accept,
                    Entity.entity(exportRequest(otelSpans).toByteArray(), "application/x-protobuf"))) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.getMediaType().toString()).isEqualTo("application/x-protobuf");
                assertThat(Status.parseFrom(actualResponse.readEntity(byte[].class))).isEqualTo(expectedStatus);
            }
        }

        @Test
        @DisplayName("an error answering a JSON request accepting any type keeps its JSON body")
        void errorAnsweringJsonRequestKeepsJsonBody() throws InvalidProtocolBufferException {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var otelSpans = rootAndChild();
            var expectedError = JsonUtils.valueToTree(
                    Map.of("errors", List.of(PROJECT_MISMATCH_ERROR)));

            try (var actualResponse = sendTraceToTwoProjects(otelSpans, workspaceName, MediaType.WILDCARD,
                    Entity.json(JsonFormat.printer().print(exportRequest(otelSpans))))) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.getMediaType().toString()).isNotEqualTo("application/x-protobuf");
                assertThat(JsonUtils.getJsonNodeFromString(actualResponse.readEntity(String.class)))
                        .isEqualTo(expectedError);
            }
        }

        @Test
        @DisplayName("a batch answered with a conflict stores none of its spans")
        void conflictingBatchStoresNoSpans() {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var otelSpans = rootAndChild();
            var firstProject = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var conflictingProject = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));

            sendProtobufTraces(otelSpans, firstProject, workspaceName, okApikey, HttpStatus.SC_OK, null);
            sendProtobufTraces(otelSpans, conflictingProject, workspaceName, okApikey, HttpStatus.SC_CONFLICT, null);

            var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceIdOf(otelSpans.getFirst()),
                    conflictingProject, workspaceName, okApikey);
            assertThat(actualSpans.content()).isEmpty();
            assertTraceStoredInProject(otelSpans, firstProject, workspaceName);
        }

        private Response sendTraceToTwoProjects(List<Span> otelSpans, String workspaceName, String accept,
                Entity<?> secondPayload) {
            sendProtobufTraces(otelSpans, "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32)),
                    workspaceName, okApikey, HttpStatus.SC_OK, null);
            return client.target(URL_TEMPLATE.formatted(baseURI))
                    .request(accept)
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .header(RequestContext.PROJECT_NAME,
                            "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32)))
                    .post(secondPayload);
        }

        @ParameterizedTest(name = "a later batch with {0} top-level spans of an existing trace stores its spans")
        @ValueSource(ints = {1, 2})
        void laterBatchWithTopLevelSpansOfExistingTraceStoresSpans(int laterTopLevelSpans) {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            var now = System.currentTimeMillis();
            var firstSpan = topLevelSpan(otelTraceId, now - 1_000);
            var laterSpans = IntStream.rangeClosed(1, laterTopLevelSpans)
                    .mapToObj(i -> topLevelSpan(otelTraceId, now - 1_000 + i * 100L))
                    .toList();

            sendProtobufTraces(List.of(firstSpan), projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);
            sendProtobufTraces(laterSpans, projectName, workspaceName, okApikey, HttpStatus.SC_OK, null);

            var expectedSpans = Stream.concat(Stream.of(firstSpan), laterSpans.stream()).toList();
            assertTraceStoredInProject(expectedSpans, projectName, workspaceName);
        }

        private Span topLevelSpan(ByteString otelTraceId, long startTimeMs) {
            return Span.newBuilder()
                    .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .setTraceId(otelTraceId)
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setParentSpanId(otelTraceId)
                    .setStartTimeUnixNano(startTimeMs * 1_000_000L)
                    .setEndTimeUnixNano((startTimeMs + 50) * 1_000_000L)
                    .build();
        }

        Stream<Arguments> agentRunUsageAboveANestedModelCallIsCountedOnce() {
            return Stream.of(
                    arguments("one request", 3),
                    arguments("a request per span", 1));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void agentRunUsageAboveANestedModelCallIsCountedOnce(String description, int spansPerRequest) {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            // The Strands Agents shape: a step without usage sits between the agent run and its model call, and a
            // reused agent adds the tokens of its earlier runs to its own total
            var agentRun = operationSpan("invoke_agent", otelTraceId, null, 600, 300);
            var step = operationSpan("execute_event_loop_cycle", otelTraceId, agentRun, null, null);
            var modelCall = operationSpan("chat", otelTraceId, step, 200, 100);

            // Exporters send the spans in the order they end
            Lists.partition(List.of(modelCall, step, agentRun), spansPerRequest)
                    .forEach(otelSpans -> sendProtobufTraces(otelSpans, projectName, workspaceName, okApikey,
                            HttpStatus.SC_OK, null));

            assertUsageAndCost(projectName, workspaceName, 3, 200, 100);
        }

        Stream<Arguments> usageThatIsNoTotalIsKept() {
            return Stream.of(
                    arguments("a model call above a tool that calls a model", "chat", 100, 3, 300, 150),
                    arguments("an agent run whose model call reports zero tokens", "invoke_agent", 0, 3, 200, 100),
                    arguments("the same, in a request per span", "invoke_agent", 0, 1, 200, 100));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void usageThatIsNoTotalIsKept(String description, String operation, int nestedInputTokens,
                int spansPerRequest, long expectedInputTokens, long expectedOutputTokens) {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName);
            var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var otelTraceId = ByteString.copyFrom(UUID.randomUUID().toString().getBytes());
            var root = operationSpan(operation, otelTraceId, null, 200, 100);
            var tool = operationSpan("execute_tool", otelTraceId, root, null, null);
            var modelCall = operationSpan("chat", otelTraceId, tool, nestedInputTokens, nestedInputTokens / 2);

            Lists.partition(List.of(modelCall, tool, root), spansPerRequest)
                    .forEach(otelSpans -> sendProtobufTraces(otelSpans, projectName, workspaceName, okApikey,
                            HttpStatus.SC_OK, null));

            assertUsageAndCost(projectName, workspaceName, 3, expectedInputTokens, expectedOutputTokens);
        }

        private void assertUsageAndCost(String projectName, String workspaceName, int expectedSpans,
                long expectedInputTokens, long expectedOutputTokens) {
            var traces = traceResourceClient.getByProjectName(projectName, okApikey, workspaceName);
            assertThat(traces).hasSize(1);
            var trace = traces.getFirst();
            assertThat(trace.spanCount()).isEqualTo(expectedSpans);
            assertThat(trace.usage()).isEqualTo(Map.of(
                    "prompt_tokens", expectedInputTokens,
                    "completion_tokens", expectedOutputTokens,
                    "total_tokens", expectedInputTokens + expectedOutputTokens));
            // gpt-4o: 2.5 USD per million input tokens, 10 USD per million output tokens
            assertThat(trace.totalEstimatedCost()).isEqualByComparingTo(
                    new BigDecimal("0.0000025").multiply(BigDecimal.valueOf(expectedInputTokens))
                            .add(new BigDecimal("0.00001").multiply(BigDecimal.valueOf(expectedOutputTokens))));
        }

        private Span operationSpan(String operation, ByteString otelTraceId, Span parent, Integer inputTokens,
                Integer outputTokens) {
            var now = System.currentTimeMillis();
            var builder = Span.newBuilder()
                    .setName(operation)
                    .setTraceId(otelTraceId)
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano((now - 1_000) * 1_000_000L)
                    .setEndTimeUnixNano(now * 1_000_000L)
                    .addAttributes(stringAttribute("gen_ai.operation.name", operation))
                    .addAttributes(stringAttribute("gen_ai.provider.name", "openai"));
            if (parent != null) {
                builder.setParentSpanId(parent.getSpanId());
            }
            if (inputTokens != null) {
                builder.addAttributes(stringAttribute("gen_ai.request.model", "gpt-4o"))
                        .addAttributes(intAttribute("gen_ai.usage.input_tokens", inputTokens))
                        .addAttributes(intAttribute("gen_ai.usage.output_tokens", outputTokens));
            }
            return builder.build();
        }

        Stream<Arguments> sendProtobufTracesOutOfWindowTimestampThrowsException() {
            var now = Instant.now();
            return Stream.of(
                    arguments("before the window", now.minus(Duration.ofHours(25)), Reason.TOO_OLD),
                    arguments("after the window", now.plus(Duration.ofHours(25)), Reason.TOO_FAR_FUTURE));
        }

        @ParameterizedTest(name = "OTel protobuf ingestion rejects a trace with timestamp {0}")
        @MethodSource
        void sendProtobufTracesOutOfWindowTimestampThrowsException(String testName, Instant instant, Reason reason) {
            // OTel derives the Opik trace id (a UUIDv7) from the span's start timestamp
            var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var timestamp = instant.toEpochMilli() * 1_000_000L;
            var otelSpan = Span.newBuilder()
                    .setName("root span")
                    .setTraceId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                    .setStartTimeUnixNano(timestamp)
                    .setEndTimeUnixNano(timestamp * 2)
                    .build();
            var expectedDetails = "id with timestamp '%s' must be in the allowed ingestion window of '%s' around now, reason '%s'"
                    .formatted(Instant.ofEpochMilli(instant.toEpochMilli()), Duration.ofHours(24), reason.getValue());
            var expectedEntity = Status.newBuilder()
                    .setMessage("Invalid UUID for id: %s".formatted(expectedDetails))
                    .build();

            sendProtobufTraces(
                    List.of(otelSpan), projectName, TEST_WORKSPACE, API_KEY, HttpStatus.SC_BAD_REQUEST, expectedEntity);
        }
    }
}
