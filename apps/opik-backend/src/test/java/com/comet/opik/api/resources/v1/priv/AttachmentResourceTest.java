package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.CreateDatasetItemsFromTracesRequest;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.Project;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanSearchStreamRequest;
import com.comet.opik.api.Trace;
import com.comet.opik.api.attachment.Attachment;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.CompleteMultipartUploadRequest;
import com.comet.opik.api.attachment.DeleteAttachmentsRequest;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.api.attachment.MultipartUploadPart;
import com.comet.opik.api.attachment.StartMultipartUploadRequest;
import com.comet.opik.api.attachment.StartMultipartUploadResponse;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MinIOContainerUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AttachmentResourceClient;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.spans.SpanAssertions;
import com.comet.opik.api.resources.utils.traces.TraceAssertions;
import com.comet.opik.domain.DatasetVersionService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.TraceEnrichmentOptions;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.AttachmentPayloadUtilsTest;
import com.comet.opik.utils.AttachmentUtilsTest;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.validation.ValidationErrorMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_DELETE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Attachment Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
@Slf4j
class AttachmentResourceTest {

    private static final String USER = UUID.randomUUID().toString();

    public static final String LARGE_FILE_NAME = "large.txt";
    public static final String FILE_NAME = "test.jpg";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> ZOOKEEPER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER);
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> MINIO = MinIOContainerUtils.newMinIOContainer();

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    private final WireMockUtils.WireMockRuntime wireMock;

    {
        Startables.deepStart(REDIS, CLICKHOUSE_CONTAINER, MYSQL, MINIO).join();
        String minioUrl = "http://%s:%d".formatted(MINIO.getHost(), MINIO.getMappedPort(9000));

        wireMock = WireMockUtils.startWireMock();

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);
        MinIOContainerUtils.setupBucketAndCredentials(minioUrl);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(REDIS.getRedisURI())
                        .runtimeInfo(wireMock.runtimeInfo())
                        .authCacheTtlInSeconds(null)
                        // The explicit settings win over the deprecated flag: an S3 API at a custom
                        // endpoint, with clients talking to it through presigned URLs
                        .isMinIO(false)
                        .minioUrl(minioUrl)
                        .customConfigs(List.of(
                                CustomConfig.builder().key("s3Config.objectStorageProvider").value("s3-compatible")
                                        .build(),
                                CustomConfig.builder().key("s3Config.objectStorageTransferMode").value("direct")
                                        .build()))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private AttachmentResourceClient attachmentResourceClient;
    private ProjectService projectService;
    private SpanResourceClient spanResourceClient;
    private TraceResourceClient traceResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private static final IdGenerator idGenerator = TestIdGeneratorFactory.create();
    public static final int MULTI_UPLOAD_CHUNK_SIZE = 6 * 1048576; //6M

    @BeforeAll
    void setUpAll(ClientSupport client, ProjectService projectService) throws SQLException {

        String baseURI = TestUtils.getBaseUrl(client);
        this.attachmentResourceClient = new AttachmentResourceClient(client);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.datasetResourceClient = new DatasetResourceClient(client, baseURI);
        this.projectService = projectService;

        ClientSupportUtils.config(client);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Test
    @DisplayName("Upload attachment with MultiPart Presign URL")
    void uploadAttachmentWithMultiPartPresignUrl() throws IOException {

        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        // Initiate upload
        StartMultipartUploadRequest startUploadRequest = factory.manufacturePojo(StartMultipartUploadRequest.class);

        log.info("Start attachment upload for workspaceId {}, projectName {}, entityId {}", workspaceId,
                startUploadRequest.projectName(),
                startUploadRequest.entityId());

        StartMultipartUploadResponse startUploadResponse = attachmentResourceClient
                .startMultiPartUpload(startUploadRequest, apiKey, workspaceName, 200);

        // Upload file using presigned url, will be done on client side (SDK)
        InputStream is = getClass().getClassLoader().getResourceAsStream(LARGE_FILE_NAME);
        byte[] fileData = IOUtils.toByteArray(is);
        List<String> eTags = uploadParts(startUploadResponse, fileData);

        CompleteMultipartUploadRequest completeUploadRequest = prepareCompleteUploadRequest(startUploadRequest,
                fileData.length, startUploadResponse.uploadId(), eTags);

        attachmentResourceClient.completeMultiPartUpload(completeUploadRequest, apiKey, workspaceName, 204);

        log.info("Complete attachment upload for workspaceId {}, projectName {}, entityId {}", workspaceId,
                startUploadRequest.projectName(),
                startUploadRequest.entityId());

        // To verify that the file was uploaded we get the list of attachments
        Project project = projectService.findByNames(workspaceId, List.of(startUploadRequest.projectName())).getFirst();
        var page = attachmentResourceClient.attachmentList(project.id(), startUploadRequest.entityType(),
                startUploadRequest.entityId(), UUID.randomUUID().toString(), apiKey, workspaceName, 200);

        var expectedPage = AttachmentUtilsTest.prepareExpectedPage(startUploadRequest, fileData.length);
        AttachmentUtilsTest.verifyPage(page, expectedPage);

        // To verify the link, we download attachment using that link
        String downloadLink = page.content().get(0).link();
        var downloadedFileData = attachmentResourceClient.downloadFileExternal(downloadLink, 200);
        assertThat(downloadedFileData).isEqualTo(fileData);

        // Delete attachment and verify it's not available
        DeleteAttachmentsRequest deleteAttachmentsRequest = AttachmentUtilsTest.prepareDeleteRequest(startUploadRequest,
                project.id());
        attachmentResourceClient.deleteAttachments(deleteAttachmentsRequest, apiKey, workspaceName, 204);

        page = attachmentResourceClient.attachmentList(project.id(), startUploadRequest.entityType(),
                startUploadRequest.entityId(), UUID.randomUUID().toString(), apiKey, workspaceName, 200);
        AttachmentUtilsTest.verifyPage(page, Attachment.AttachmentPage.empty(1));

        // Try to download deleted file, should fail
        attachmentResourceClient.downloadFileExternal(downloadLink, 404);
    }

    @Test
    @DisplayName("Upload through the backend should fail in direct transfer mode")
    void directS3UploadShouldFailTest() throws IOException {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        // Initiate upload
        AttachmentInfo attachmentInfo = factory.manufacturePojo(AttachmentInfo.class);
        InputStream is = getClass().getClassLoader().getResourceAsStream(FILE_NAME);
        byte[] fileData = IOUtils.toByteArray(is);
        attachmentResourceClient.uploadAttachment(attachmentInfo, fileData, apiKey, workspaceName, 403);
    }

    @Test
    @DisplayName("Download through the backend should fail in direct transfer mode")
    void directS3DownloadShouldFailTest() throws IOException {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        // Initiate upload
        AttachmentInfo attachmentInfo = factory.manufacturePojo(AttachmentInfo.class);
        attachmentResourceClient.downloadAttachment(attachmentInfo.fileName(), attachmentInfo.containerId(),
                attachmentInfo.mimeType(), attachmentInfo.entityType(), attachmentInfo.entityId(), apiKey,
                workspaceName, 403);
    }

    @Test
    @DisplayName("Span get and find reinject auto-stripped attachments from S3")
    void spanGetAndFindReinjectAttachmentsFromS3() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

        var span = factory.manufacturePojo(Span.class).toBuilder()
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build();
        spanResourceClient.createSpan(span, apiKey, workspaceName);

        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var actualById = spanResourceClient.getById(span.id(), workspaceName, apiKey);
            SpanAssertions.assertSpan(List.of(actualById), List.of(span), USER);
        });
        var actualPage = spanResourceClient.getByTraceIdAndProject(span.traceId(), span.projectName(),
                workspaceName, apiKey);
        SpanAssertions.assertSpan(actualPage.content(), List.of(span), USER);
    }

    @Test
    @DisplayName("Span search reinjects attachments by default and returns references with strip_attachments")
    void spanSearchHonorsStripAttachments() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

        var span = factory.manufacturePojo(Span.class).toBuilder()
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build();
        spanResourceClient.createSpan(span, apiKey, workspaceName);
        var request = SpanSearchStreamRequest.builder()
                .projectName(span.projectName())
                .truncate(false)
                .build();

        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var actual = spanResourceClient.getStreamAndAssertContent(apiKey, workspaceName, request);
            SpanAssertions.assertSpan(actual, List.of(span), USER);
        });
        var stripped = spanResourceClient.getById(span.id(), workspaceName, apiKey, true);
        assertThat(stripped.input()).isNotEqualTo(span.input());
        var actualStripped = spanResourceClient.getStreamAndAssertContent(apiKey, workspaceName,
                request.toBuilder().stripAttachments(true).build());
        SpanAssertions.assertSpan(actualStripped, List.of(span.toBuilder().input(stripped.input()).build()), USER);
    }

    @Test
    @DisplayName("Span find reinjects every span of a trace, each with attachments in input and output")
    void spanFindReinjectsEverySpanOfATrace() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

        var traceId = idGenerator.generateId();
        String projectName = UUID.randomUUID().toString();
        var spans = Stream.generate(() -> factory.manufacturePojo(Span.class).toBuilder()
                .traceId(traceId)
                .projectName(projectName)
                .input(imagePayload())
                .output(imagePayload())
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build())
                .limit(5)
                .toList();
        spans.forEach(span -> spanResourceClient.createSpan(span, apiKey, workspaceName));

        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var actualPage = spanResourceClient.getByTraceIdAndProject(traceId, projectName, workspaceName, apiKey);
            // Newest first: span ids are time-ordered
            SpanAssertions.assertSpan(actualPage.content(), spans.reversed(), USER);
        });
    }

    @Test
    @DisplayName("Trace get reinjects auto-stripped attachments from S3")
    void traceGetReinjectsAttachmentsFromS3() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .threadId(null)
                .comments(null)
                .totalEstimatedCost(null)
                .usage(null)
                .build();
        traceResourceClient.createTrace(trace, apiKey, workspaceName);

        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var actual = traceResourceClient.getById(trace.id(), workspaceName, apiKey);
            TraceAssertions.assertTraces(List.of(actual), List.of(trace), USER);
        });
    }

    @Test
    @DisplayName("Adding a trace to a dataset stores the trace's and its spans' attachments as base64")
    void addTraceToDatasetStoresTraceAndSpanAttachments() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .input(imagePayload())
                .output(imagePayload())
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .threadId(null)
                .comments(null)
                .totalEstimatedCost(null)
                .usage(null)
                .build();
        traceResourceClient.createTrace(trace, apiKey, workspaceName);
        var span = factory.manufacturePojo(Span.class).toBuilder()
                .traceId(trace.id())
                .projectName(trace.projectName())
                .parentSpanId(null)
                // The trace's usage and cost add up its spans'; the expected trace has none
                .usage(null)
                .totalEstimatedCost(null)
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build();
        spanResourceClient.createSpan(span, apiKey, workspaceName);
        // The attachments are uploaded asynchronously
        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            TraceAssertions.assertTraces(List.of(traceResourceClient.getById(trace.id(), workspaceName, apiKey)),
                    List.of(trace), USER);
            SpanAssertions.assertSpan(List.of(spanResourceClient.getById(span.id(), workspaceName, apiKey)),
                    List.of(span), USER);
        });
        // Its times and metadata as stored (the server adds the provider), which the item copies
        var storedSpan = spanResourceClient.getById(span.id(), workspaceName, apiKey);

        var datasetId = datasetResourceClient.createDataset(DatasetResourceClient.buildDataset(factory).toBuilder()
                .id(null)
                .type(DatasetType.DATASET)
                .build(), apiKey, workspaceName);
        datasetResourceClient.createDatasetItemsFromTraces(datasetId, CreateDatasetItemsFromTracesRequest.builder()
                .traceIds(Set.of(trace.id()))
                .enrichmentOptions(TraceEnrichmentOptions.builder()
                        .includeSpans(true)
                        .includeTags(false)
                        .includeFeedbackScores(false)
                        .includeComments(false)
                        .includeUsage(false)
                        .includeMetadata(false)
                        .build())
                .build(), apiKey, workspaceName);

        var expectedSpan = JsonUtils.createObjectNode()
                .put("id", span.id().toString())
                .put("name", span.name())
                .put("type", span.type().toString())
                .put("start_time", storedSpan.startTime().toString())
                .put("end_time", storedSpan.endTime().toString())
                .<ObjectNode>set("input", span.input())
                .<ObjectNode>set("output", span.output())
                .<ObjectNode>set("metadata", storedSpan.metadata());
        var expectedData = Map.of(
                "input", trace.input(),
                "expected_output", trace.output(),
                "spans", JsonUtils.createArrayNode().add(expectedSpan));

        var actualData = datasetResourceClient.getDatasetItems(datasetId, 1, 10, DatasetVersionService.LATEST_TAG,
                apiKey, workspaceName).content().stream()
                .map(DatasetItem::data)
                .toList();
        assertThat(actualData).containsExactly(expectedData);
    }

    @Test
    @DisplayName("A reference to another span's attachment is not reinjected")
    void referenceToAnotherSpansAttachmentIsNotReinjected() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var owner = factory.manufacturePojo(Span.class).toBuilder()
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build();
        spanResourceClient.createSpan(owner, apiKey, workspaceName);
        var projectId = projectService.findByNames(workspaceId, List.of(owner.projectName())).getFirst().id();
        var ownersFile = Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).until(
                () -> attachmentResourceClient.attachmentList(projectId, EntityType.SPAN, owner.id(),
                        UUID.randomUUID().toString(), apiKey, workspaceName, 200).content(),
                content -> content.size() == 1).getFirst().fileName();

        // Its own attachment is reinjected, the other span's reference stays
        String ownImage = AttachmentPayloadUtilsTest.createLargeJpegBase64();
        var other = owner.toBuilder()
                .id(idGenerator.generateId())
                .input(JsonUtils.readTree("{\"image\": \"%s\", \"stolen\": \"[%s]\"}".formatted(ownImage,
                        ownersFile)))
                .build();
        spanResourceClient.createSpan(other, apiKey, workspaceName);

        Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var actual = spanResourceClient.getById(other.id(), workspaceName, apiKey);
            SpanAssertions.assertSpan(List.of(actual), List.of(other), USER);
        });
    }

    @Test
    @DisplayName("A span in another workspace with the same id and reference does not get the attachment")
    void sameSpanIdInAnotherWorkspaceDoesNotGetTheAttachment() {
        String ownerWorkspaceName = UUID.randomUUID().toString();
        String ownerApiKey = UUID.randomUUID().toString();
        String ownerWorkspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(ownerApiKey, ownerWorkspaceName, ownerWorkspaceId);
        String otherWorkspaceName = UUID.randomUUID().toString();
        String otherApiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(otherApiKey, otherWorkspaceName, UUID.randomUUID().toString());

        var owner = factory.manufacturePojo(Span.class).toBuilder()
                .input(imagePayload())
                .output(JsonUtils.readTree("{}"))
                .metadata(JsonUtils.readTree("{}"))
                .feedbackScores(null)
                .build();
        spanResourceClient.createSpan(owner, ownerApiKey, ownerWorkspaceName);
        var projectId = projectService.findByNames(ownerWorkspaceId, List.of(owner.projectName())).getFirst().id();
        var ownersFile = Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).until(
                () -> attachmentResourceClient.attachmentList(projectId, EntityType.SPAN, owner.id(),
                        UUID.randomUUID().toString(), ownerApiKey, ownerWorkspaceName, 200).content(),
                content -> content.size() == 1).getFirst().fileName();

        // Same id, project name and reference, but in another workspace
        var other = owner.toBuilder()
                .input(JsonUtils.readTree("{\"image\": \"[%s]\"}".formatted(ownersFile)))
                .build();
        spanResourceClient.createSpan(other, otherApiKey, otherWorkspaceName);

        var actualOther = spanResourceClient.getById(other.id(), otherWorkspaceName, otherApiKey);
        SpanAssertions.assertSpan(List.of(actualOther), List.of(other), USER);
        var actualOwner = spanResourceClient.getById(owner.id(), ownerWorkspaceName, ownerApiKey);
        SpanAssertions.assertSpan(List.of(actualOwner), List.of(owner), USER);
    }

    private static JsonNode imagePayload() {
        return JsonUtils.readTree("{\"image\": \"%s\"}".formatted(AttachmentPayloadUtilsTest.createLargeJpegBase64()));
    }

    Stream<Arguments> completeUploadWithInvalidParts() {
        var validPart = MultipartUploadPart.builder()
                .eTag(RandomStringUtils.secure().nextAlphanumeric(32))
                .partNumber(1)
                .build();
        return Stream.of(
                arguments(List.of(), List.of("uploadedFileParts must not be empty")),
                arguments(Collections.singletonList(null),
                        List.of("uploadedFileParts[0].<list element> must not be null")),
                arguments(List.of(validPart.toBuilder().eTag(null).build()),
                        List.of("uploadedFileParts[0].eTag must not be blank")),
                arguments(List.of(validPart.toBuilder().eTag(" ").build()),
                        List.of("uploadedFileParts[0].eTag must not be blank")),
                arguments(List.of(validPart.toBuilder().partNumber(null).build()),
                        List.of("uploadedFileParts[0].partNumber must not be null")));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("Complete upload with invalid parts is rejected before reaching S3")
    void completeUploadWithInvalidParts(List<MultipartUploadPart> uploadedFileParts, List<String> expectedErrors) {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var startUploadRequest = factory.manufacturePojo(StartMultipartUploadRequest.class);
        var completeUploadRequest = prepareCompleteUploadRequest(startUploadRequest,
                RandomUtils.secure().randomLong(1, 1_000_000), UUID.randomUUID().toString(), List.of())
                .toBuilder()
                .uploadedFileParts(uploadedFileParts)
                .build();

        try (var actualResponse = attachmentResourceClient.completeMultiPartUploadWithResponse(
                completeUploadRequest, apiKey, workspaceName)) {
            assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_CONTENT);
            assertThat(actualResponse.readEntity(ValidationErrorMessage.class).getErrors())
                    .isEqualTo(expectedErrors);
        }
    }

    private List<String> uploadParts(StartMultipartUploadResponse startUploadResponse, byte[] data) {
        List<String> eTags = new ArrayList<>();
        for (int i = 0; i < startUploadResponse.preSignUrls().size(); i++) {
            int chunkToUpload = i == startUploadResponse.preSignUrls().size() - 1
                    ? data.length - i * MULTI_UPLOAD_CHUNK_SIZE
                    : MULTI_UPLOAD_CHUNK_SIZE;
            byte[] partData = new byte[chunkToUpload];
            System.arraycopy(data, i * MULTI_UPLOAD_CHUNK_SIZE, partData, 0, chunkToUpload);
            String eTag = attachmentResourceClient.uploadFileExternal(startUploadResponse.preSignUrls().get(i),
                    partData);

            eTags.add(eTag);
        }

        return eTags;
    }

    private CompleteMultipartUploadRequest prepareCompleteUploadRequest(StartMultipartUploadRequest startUploadRequest,
            long fileSize, String uploadId, List<String> eTags) {
        List<MultipartUploadPart> uploadedFileParts = new ArrayList<>();
        for (int i = 1; i <= eTags.size(); i++) {
            uploadedFileParts.add(MultipartUploadPart.builder()
                    .eTag(eTags.get(i - 1))
                    .partNumber(i)
                    .build());
        }

        return CompleteMultipartUploadRequest.builder()
                .fileName(startUploadRequest.fileName())
                .entityType(startUploadRequest.entityType())
                .entityId(startUploadRequest.entityId())
                .projectName(startUploadRequest.projectName())
                .fileSize(fileSize)
                .uploadId(uploadId)
                .uploadedFileParts(uploadedFileParts)
                .build();
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        private String baseURI;
        private ClientSupport client;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.baseURI = TestUtils.getBaseUrl(client);
            this.client = client;
        }

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var base = "/v1/private/attachment";
            var id = UUID.randomUUID();
            var fileName = RandomStringUtils.secure().nextAlphanumeric(10);
            return Stream.of(
                    ProtectedEndpoint.post(base + "/upload-start", TRACE_SPAN_THREAD_LOG),
                    ProtectedEndpoint.post(base + "/upload-complete", TRACE_SPAN_THREAD_LOG),
                    ProtectedEndpoint.put(base + "/upload?file_name=" + fileName + "&entity_type=trace&entity_id=" + id,
                            TRACE_SPAN_THREAD_LOG),
                    ProtectedEndpoint.post(base + "/delete", TRACE_DELETE));
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("protectedEndpoints")
        @DisplayName("Endpoint passes exactly its required permissions to the auth endpoint")
        void endpointPassesExactlyItsRequiredPermissions(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest(name = "{0} without {1}")
        @MethodSource("permissionDenials")
        @DisplayName("Endpoint returns 403 when a required permission is denied")
        void endpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }
    }
}
