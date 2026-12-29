package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailModel;
import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailTrainingRun;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MinIOContainerUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.domain.GuardrailTrainingService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.http.HttpStatus;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.api.GuardrailTrainingRunStatus.FAILED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.QUEUED;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Training with {@code guardrailsTraining.datasetTransport} INLINE, opik-inference being WireMock: the submit carries
 * the member's rows instead of naming an object, so a deployment whose opik-inference cannot read its storage still
 * trains. The rows are read from the file this side stored, so the poll's re-submit sends them again, and a run
 * whose file is gone fails instead of being submitted without them. The rest of fine-tuning, with the default
 * S3_URI transport, is {@link GuardrailsFineTuningEndToEndTest}.
 */
@DisplayName("Guardrails training with an inline dataset")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailsInlineTrainingDatasetTest {

    private static final String MODELS_PATH = "/v1/private/guardrails/models";
    private static final String TRAINING_RUNS_PATH = "/v1/training/runs";
    private static final String TRAINING_RUNS_STATUS_PATH = "/v1/training/runs/status";
    private static final String USER = randomUUID().toString();
    private static final String PROMPT = "Does the text promise a refund?";
    private static final String DATASET_GONE = "Training run dataset not found";
    /** How long a run opik-inference does not report is left alone; the poll submits it again past it. */
    private static final Duration GRACE_PERIOD = Duration.ofSeconds(15);
    private static final Duration POLL_INTERVAL = GRACE_PERIOD.dividedBy(3);
    /** Rows as a member uploads them, one carrying a field of their own, which travels with it. */
    private static final String DATASET = IntStream.range(0, 20)
            .mapToObj(index -> index == 0
                    ? "{\"text\": \"refund 0\", \"label\": \"yes\", \"source\": \"ticket-1\"}"
                    : "{\"text\": \"refund %d\", \"label\": \"%s\"}".formatted(index, index % 2 == 0 ? "yes" : "no"))
            .collect(Collectors.joining("\n"));

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final GenericContainer<?> MINIO = MinIOContainerUtils.newMinIOContainer();
    private final WireMockUtils.WireMockRuntime wireMock;
    private final String minioUrl;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER, MINIO).join();
        wireMock = WireMockUtils.startWireMock();
        minioUrl = "http://%s:%d".formatted(MINIO.getHost(), MINIO.getMappedPort(9000));
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);
        MigrationUtils.runMysqlDbMigration(MYSQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);
        MinIOContainerUtils.setupBucketAndCredentials(minioUrl);
        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .minioUrl(minioUrl)
                        .isMinIO(true)
                        .customConfigs(List.of(
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "serviceToggles.guardrailsValidationsEnabled", "true"),
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "serviceToggles.guardrailsFineTuningEnabled", "true"),
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "guardrailsTraining.datasetTransport", "INLINE"),
                                // The shipped grace period is minutes; these tests wait it out, and it can go no
                                // lower than three poll intervals of five seconds.
                                new TestDropwizardAppExtensionUtils.CustomConfig("guardrailsTraining.pollInterval",
                                        POLL_INTERVAL.toSeconds() + "s"),
                                new TestDropwizardAppExtensionUtils.CustomConfig("guardrailsTraining.lockDuration",
                                        POLL_INTERVAL.minusSeconds(1).toSeconds() + "s"),
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "guardrailsTraining.lostGracePeriod", GRACE_PERIOD.toSeconds() + "s"),
                                // The tests poll by hand, so the job must not poll between their steps.
                                new TestDropwizardAppExtensionUtils.CustomConfig("guardrailsTraining.pollEnabled",
                                        "false"),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl()),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                        randomUUID().toString())))
                        .build());
    }

    private ClientSupport client;
    private GuardrailTrainingService trainingService;
    private S3Client s3;
    // The app's client mangles multipart Content-Type headers, so uploads go through a client of their own.
    private Client multipartClient;
    private String baseURI;

    @BeforeAll
    void setUpAll(ClientSupport client, GuardrailTrainingService trainingService) {
        this.client = client;
        this.trainingService = trainingService;
        this.baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        multipartClient = ClientBuilder.newClient().register(MultiPartFeature.class);
        s3 = S3Client.builder()
                .endpointOverride(URI.create(minioUrl))
                .forcePathStyle(true)
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials
                        .create(MinIOContainerUtils.MINIO_USER, MinIOContainerUtils.MINIO_PASSWORD)))
                .build();
    }

    @AfterAll
    void tearDownAll() {
        multipartClient.close();
        s3.close();
        wireMock.server().stop();
    }

    /** opik-inference as a test starts: a submit queues any run, and the status call knows no run. */
    @BeforeEach
    void stubOpikInference() {
        wireMock.server().resetAll();
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{jsonPath request.body '$.run_id'}}\",\"status\":\"queued\","
                                + "\"created_at\":\"2026-12-01T10:00:00Z\"}")
                        .withTransformers("response-template")));
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_STATUS_PATH))
                .willReturn(okJson("{\"runs\":[]}")));
    }

    @Test
    @DisplayName("the submit carries the rows, names no object, and the file is still stored for a retrain")
    void submitCarriesTheRowsAndNamesNoObject() {
        var workspace = newWorkspace();

        var modelId = create(workspace);
        var runId = latestRun(workspace, modelId).id();

        // Every row of the file, the member's own field with it, and nothing of this deployment's storage named.
        verifySubmitCarriesTheRows(runId, 1);
        // The rows are still this deployment's own file, which a retrain of the model and a member's download read.
        assertThat(object(datasetKey(workspace, runId)).lines())
                .containsExactlyElementsOf(DATASET.lines().toList());
    }

    @Test
    @DisplayName("the poll's re-submit carries the same rows, read from the stored file")
    void resubmitCarriesTheSameRows() throws InterruptedException {
        var workspace = newWorkspace();
        var modelId = create(workspace);
        var runId = latestRun(workspace, modelId).id();

        // opik-inference does not report the run, so past the grace period the poll submits it again.
        Thread.sleep(GRACE_PERIOD.plusSeconds(1).toMillis());
        trainingService.poll();

        verifySubmitCarriesTheRows(runId, 2);
        assertThat(latestRun(workspace, modelId).status()).isEqualTo(QUEUED);
    }

    @Test
    @DisplayName("a run whose stored rows are gone fails, with nothing sent")
    void runWhoseStoredRowsAreGoneFails() throws InterruptedException {
        var workspace = newWorkspace();
        var modelId = create(workspace);
        var runId = latestRun(workspace, modelId).id();

        // Nothing deletes a run's file while its row lives, so this is storage having lost it.
        s3.deleteObject(DeleteObjectRequest.builder()
                .bucket(MinIOContainerUtils.MINIO_BUCKET)
                .key(datasetKey(workspace, runId))
                .build());
        Thread.sleep(GRACE_PERIOD.plusSeconds(1).toMillis());
        trainingService.poll();

        // Failed for good, rather than left queued until the accept deadline: no attempt could ever be submitted.
        var run = latestRun(workspace, modelId);
        assertThat(run.id()).isEqualTo(runId);
        assertThat(run.status()).isEqualTo(FAILED);
        assertThat(run.statusMessage()).isEqualTo(DATASET_GONE);
        assertThat(run.metadata().path("retryable").asBoolean()).isFalse();
        // Only the submit the create made: the poll sent none.
        wireMock.server().verify(1, submitsOf(runId));
    }

    /** The run's submits so far, each carrying every row of the stored file and naming no object. */
    private void verifySubmitCarriesTheRows(UUID runId, int count) {
        wireMock.server().verify(count, submitsOf(runId)
                .withRequestBody(matchingJsonPath("$.dataset",
                        equalToJson("[%s]".formatted(String.join(",", DATASET.lines().toList())))))
                .withRequestBody(matchingJsonPath("$.question.instructions", equalTo(PROMPT)))
                .withRequestBody(notMatching(".*dataset_uri.*")));
    }

    /**
     * The submits of this run only: the app's MySQL is reused across test classes and the poll reads every run in
     * flight, so other tests' runs are submitted again too.
     */
    private static RequestPatternBuilder submitsOf(UUID runId) {
        return postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(runId.toString())));
    }

    /** A workspace whose organization has guardrails. */
    private Workspace newWorkspace() {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(), workspace.id(),
                USER);
        AuthTestUtils.mockWorkspaceFeature(wireMock.server(), workspace.apiKey(), workspace.name(), "guardrails",
                true);
        return workspace;
    }

    private UUID create(Workspace workspace) {
        var multiPart = new FormDataMultiPart().field("name", "model-" + randomUUID());
        multiPart.bodyPart(new FormDataBodyPart("config",
                JsonUtils.writeValueAsString(GuardrailModelConfig.builder().prompt(PROMPT).build()),
                MediaType.APPLICATION_JSON_TYPE));
        multiPart.bodyPart(new FormDataBodyPart("file",
                new ByteArrayInputStream(DATASET.getBytes(StandardCharsets.UTF_8)),
                MediaType.APPLICATION_OCTET_STREAM_TYPE));
        try (var response = multipartClient.target(baseURI + MODELS_PATH).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .post(Entity.entity(multiPart, multiPart.getMediaType()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    private GuardrailTrainingRun latestRun(Workspace workspace, UUID modelId) {
        try (var response = request(workspace, MODELS_PATH + "/" + modelId).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailModel.class).latestRun();
        }
    }

    private Invocation.Builder request(Workspace workspace, String path) {
        return client.target(baseURI + path).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
    }

    private static String datasetKey(Workspace workspace, UUID runId) {
        return "guardrails/%s/datasets/%s/train.jsonl".formatted(workspace.id(), runId);
    }

    private String object(String key) {
        var request = GetObjectRequest.builder().bucket(MinIOContainerUtils.MINIO_BUCKET).key(key).build();
        try (var object = s3.getObject(request)) {
            return new String(object.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private record Workspace(String apiKey, String name, String id) {
    }
}
