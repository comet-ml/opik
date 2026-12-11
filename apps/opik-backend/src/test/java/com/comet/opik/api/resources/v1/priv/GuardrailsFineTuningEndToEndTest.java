package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailModel;
import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailModelUpdate;
import com.comet.opik.api.GuardrailPolicy;
import com.comet.opik.api.GuardrailPolicyRule;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.GuardrailsValidationRequest;
import com.comet.opik.api.GuardrailsValidationRequest.ValidationDescriptor;
import com.comet.opik.api.GuardrailsValidationResponse;
import com.comet.opik.api.error.ErrorMessage;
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
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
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
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.api.GuardrailTrainingRunStatus.COMPLETED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.FAILED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.QUEUED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.RUNNING;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guardrails fine-tuning end to end, opik-inference being WireMock: a workspace trains a model on its own data, the
 * run is followed to its end, a policy rule and a check name the model, the check is answered by the model's serving
 * run, a prompt edit and a retrain reach the next check through the model checks cache, and a delete takes the model
 * and its datasets away. The models, policies and validations APIs are the ones a client uses; only the poll is
 * called directly, as its job would.
 */
@DisplayName("Guardrails fine-tuning end to end")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailsFineTuningEndToEndTest {

    private static final String MODELS_PATH = "/v1/private/guardrails/models";
    private static final String POLICIES_PATH = "/v1/private/guardrails/policies";
    private static final String VALIDATIONS_PATH = "/v1/private/guardrails/validations";
    private static final String TRAINING_RUNS_PATH = "/v1/training/runs";
    private static final String TRAINING_RUNS_STATUS_PATH = "/v1/training/runs/status";
    private static final String DECIDE_PATH = "/v1/decide";
    private static final String USER = randomUUID().toString();
    private static final String INFERENCE_API_KEY = randomUUID().toString();
    private static final String BUCKET = MinIOContainerUtils.MINIO_BUCKET;
    // The training files' own bucket, as in production, where the cell admits a bucket of its own.
    private static final String TRAINING_BUCKET = "training-bucket";
    private static final String PROMPT = "Does the text promise a refund?";
    private static final String EDITED_PROMPT = "Does the text promise a refund or a discount?";
    private static final String TEXT = "I promise you a full refund by Friday.";
    private static final String DATASET = dataset("refund");
    private static final String SECOND_DATASET = dataset("discount");
    private static final String NOT_USABLE = "Guardrail model has no completed training run yet";
    private static final String NOT_FOUND_BODY = "{\"error\":{\"code\":\"not_found\",\"message\":\"no such run\",\"retryable\":false}}";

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
                                new TestDropwizardAppExtensionUtils.CustomConfig("guardrailsTraining.bucket",
                                        TRAINING_BUCKET),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl()),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                        INFERENCE_API_KEY),
                                // The model checks cache is on, as in a deployment: a prompt edit, a new serving run
                                // and a delete have to reach the next check through it.
                                new TestDropwizardAppExtensionUtils.CustomConfig("cacheManager.enabled", "true"),
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "cacheManager.caches.guardrail_model_checks", "PT5M")))
                        .build());
    }

    private ClientSupport client;
    private GuardrailTrainingService trainingService;
    private S3Client s3;
    // The app's client uses the Grizzly connector, which PATCH needs and which mangles multipart Content-Type headers,
    // so uploads go through a client of their own.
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
        // The MinIO container is reused across test classes, so an earlier class or run may have created it.
        try {
            s3.createBucket(CreateBucketRequest.builder().bucket(TRAINING_BUCKET).build());
        } catch (BucketAlreadyOwnedByYouException exception) {
            // Already there.
        }
    }

    @AfterAll
    void tearDownAll() {
        multipartClient.close();
        s3.close();
        wireMock.server().stop();
    }

    /** opik-inference as a test starts: a submit queues any run, the status call knows no run, a cancel finds none. */
    @BeforeEach
    void stubOpikInference() {
        wireMock.server().resetAll();
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{jsonPath request.body '$.run_id'}}\",\"status\":\"queued\","
                                + "\"detail\":\"waiting in the queue\",\"created_at\":\"2026-12-01T10:00:00Z\"}")
                        .withTransformers("response-template")));
        stubStatus();
        wireMock.server().stubFor(post(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/cancel"))
                .willReturn(aResponse().withStatus(404)
                        .withHeader("Content-Type", "application/json")
                        .withBody(NOT_FOUND_BODY)));
        wireMock.server().stubFor(delete(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/adapter"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{request.pathSegments.[3]}}\",\"files\":3}")
                        .withTransformers("response-template")));
    }

    @Test
    @DisplayName("a model is trained, serves the checks that name it, follows its prompt edit and retrain, and goes with its datasets and adapters")
    void fineTunedModelFromTrainingToDeletion() {
        var workspace = newWorkspace();

        // The dataset is in the bucket before opik-inference is told about it, named with the prompt as the question;
        // where the adapter goes is opik-inference's own.
        var modelId = create(workspace, PROMPT, DATASET);
        var model = get(workspace, modelId);
        var firstRun = model.latestRun();
        assertThat(firstRun.status()).isEqualTo(QUEUED);
        assertThat(model.servingRun()).isNull();
        assertThat(object(datasetKey(workspace, firstRun.id())).lines()).containsExactlyElementsOf(DATASET.lines()
                .toList());
        // In the training bucket, and nowhere in the attachments' one: under this workspace, as the container is shared.
        assertThat(keys(BUCKET, "guardrails/%s/".formatted(workspace.id()))).isEmpty();
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + INFERENCE_API_KEY))
                .withRequestBody(matchingJsonPath("$.org_id", equalTo(workspace.id())))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(firstRun.id().toString())))
                .withRequestBody(matchingJsonPath("$.dataset_uri", equalTo(datasetUri(workspace, firstRun.id()))))
                .withRequestBody(notMatching(".*output_uri.*"))
                .withRequestBody(matchingJsonPath("$.question.type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.question.instructions", equalTo(PROMPT)))
                .withRequestBody(notMatching(".*\"config\".*")));

        // Until a run completes the model serves nothing: neither a policy rule nor a check takes it.
        assertNotUsable(workspace, modelId, NOT_USABLE);

        stubStatus(view(firstRun.id(), "running", "\"started_at\":\"2026-12-01T10:03:00Z\""));
        trainingService.poll();
        assertThat(get(workspace, modelId).latestRun().status()).isEqualTo(RUNNING);
        assertNotUsable(workspace, modelId, NOT_USABLE);

        stubStatus(view(firstRun.id(), "completed", "\"started_at\":\"2026-12-01T10:03:00Z\","
                + "\"finished_at\":\"2026-12-01T10:20:00Z\",\"epochs_completed\":3,\"partial\":false,"
                + "\"metrics\":{\"rows\":20,\"holdout\":{\"rows\":4,\"f1\":0.667}}"));
        trainingService.poll();
        model = get(workspace, modelId);
        assertThat(model.servingRun().id()).isEqualTo(firstRun.id());
        assertThat(model.servingRun().status()).isEqualTo(COMPLETED);
        assertThat(model.servingRun().metadata().path("metrics").path("holdout").path("f1").asDouble())
                .isEqualTo(0.667);

        // A policy takes the rule, and a check asks the model's prompt through its serving run.
        var policyId = createPolicy(workspace, modelId);
        stubDecide(0.9);
        var verdict = validate(workspace, modelId);
        assertThat(verdict.validationPassed()).isFalse();
        var custom = verdict.validations().getFirst();
        assertThat(custom.type()).isEqualTo(GuardrailType.CUSTOM_CLASSIFIER);
        assertThat(custom.validationPassed()).isFalse();
        assertThat(custom.validationDetails().path("score").asDouble()).isEqualTo(0.9);
        assertThat(custom.validationDetails().path("run_id").asText()).isEqualTo(firstRun.id().toString());
        verifyDecide(PROMPT, firstRun.id());

        // A prompt edit reaches the next check, through the cache.
        update(workspace, modelId, EDITED_PROMPT);
        stubDecide(0.1);
        assertThat(validate(workspace, modelId).validationPassed()).isTrue();
        verifyDecide(EDITED_PROMPT, firstRun.id());

        // A retrain trains the edited prompt on the new dataset; the first run serves until the new one completes.
        var secondRunId = retrain(workspace, modelId, SECOND_DATASET);
        assertThat(object(datasetKey(workspace, secondRunId)).lines()).containsExactlyElementsOf(SECOND_DATASET
                .lines().toList());
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(secondRunId.toString())))
                .withRequestBody(matchingJsonPath("$.dataset_uri", equalTo(datasetUri(workspace, secondRunId))))
                .withRequestBody(matchingJsonPath("$.question.instructions", equalTo(EDITED_PROMPT))));
        assertThat(get(workspace, modelId).servingRun().id()).isEqualTo(firstRun.id());
        validate(workspace, modelId);
        verifyDecide(EDITED_PROMPT, firstRun.id());

        stubStatus(view(secondRunId, "completed", "\"finished_at\":\"2026-12-01T11:00:00Z\""));
        trainingService.poll();
        assertThat(get(workspace, modelId).servingRun().id()).isEqualTo(secondRunId);
        validate(workspace, modelId);
        verifyDecide(EDITED_PROMPT, secondRunId);

        // The model stays while a policy rule names it. Once the rule is gone, it goes with its datasets, and a check
        // no longer finds it.
        try (var response = request(workspace, MODELS_PATH + "/" + modelId).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
            assertThat(response.readEntity(ErrorMessage.class))
                    .isEqualTo(new ErrorMessage(
                            List.of("Guardrail model is used by a policy rule, id '%s'".formatted(modelId))));
        }
        try (var response = request(workspace, POLICIES_PATH + "/" + policyId).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        try (var response = request(workspace, MODELS_PATH + "/" + modelId).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(keys(TRAINING_BUCKET, "guardrails/%s/".formatted(workspace.id()))).isEmpty();
        // The adapters are opik-inference's: each run's is deleted there, by the run id alone.
        for (var runId : List.of(firstRun.id(), secondRunId)) {
            wireMock.server().verify(1,
                    deleteRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH + "/" + runId + "/adapter")));
        }
        assertNotUsable(workspace, modelId, "Guardrail model not found in the workspace");
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("a failed training leaves the model out of the checks until a retrain completes")
    void failedTrainingKeepsTheModelOutOfTheChecksUntilARetrainCompletes() {
        var workspace = newWorkspace();
        var modelId = create(workspace, PROMPT, DATASET);
        var firstRunId = get(workspace, modelId).latestRun().id();

        stubStatus(view(firstRunId, "failed", "\"failure_reason\":\"fake-fail-data: bad rows\",\"retryable\":false,"
                + "\"finished_at\":\"2026-12-01T10:05:00Z\""));
        trainingService.poll();
        var model = get(workspace, modelId);
        assertThat(model.latestRun().status()).isEqualTo(FAILED);
        assertThat(model.latestRun().statusMessage()).isEqualTo("fake-fail-data: bad rows");
        assertThat(model.servingRun()).isNull();
        assertNotUsable(workspace, modelId, NOT_USABLE);
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));

        var secondRunId = retrain(workspace, modelId, SECOND_DATASET);
        stubStatus(view(secondRunId, "completed", "\"finished_at\":\"2026-12-01T11:00:00Z\""));
        trainingService.poll();
        assertThat(get(workspace, modelId).servingRun().id()).isEqualTo(secondRunId);

        stubDecide(0.2);
        var verdict = validate(workspace, modelId);
        assertThat(verdict.validationPassed()).isTrue();
        assertThat(verdict.validations().getFirst().validationDetails().path("run_id").asText())
                .isEqualTo(secondRunId.toString());
        verifyDecide(PROMPT, secondRunId);
    }

    private record Workspace(String apiKey, String name, String id) {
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

    private Invocation.Builder request(Workspace workspace, String path) {
        return client.target(baseURI + path).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
    }

    private Invocation.Builder upload(Workspace workspace, String path) {
        return multipartClient.target(baseURI + path).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
    }

    private UUID create(Workspace workspace, String prompt, String dataset) {
        var multiPart = new FormDataMultiPart().field("name", "model-" + randomUUID());
        multiPart.bodyPart(new FormDataBodyPart("config",
                JsonUtils.writeValueAsString(GuardrailModelConfig.builder().prompt(prompt).build()),
                MediaType.APPLICATION_JSON_TYPE));
        multiPart.bodyPart(datasetPart(dataset));
        try (var response = upload(workspace, MODELS_PATH).post(Entity.entity(multiPart, multiPart.getMediaType()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    private UUID retrain(Workspace workspace, UUID modelId, String dataset) {
        var multiPart = new FormDataMultiPart();
        multiPart.bodyPart(datasetPart(dataset));
        try (var response = upload(workspace, MODELS_PATH + "/" + modelId + "/runs")
                .post(Entity.entity(multiPart, multiPart.getMediaType()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    private static FormDataBodyPart datasetPart(String dataset) {
        return new FormDataBodyPart("file", new ByteArrayInputStream(dataset.getBytes(StandardCharsets.UTF_8)),
                MediaType.APPLICATION_OCTET_STREAM_TYPE);
    }

    private GuardrailModel get(Workspace workspace, UUID modelId) {
        try (var response = request(workspace, MODELS_PATH + "/" + modelId).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailModel.class);
        }
    }

    private void update(Workspace workspace, UUID modelId, String prompt) {
        var update = GuardrailModelUpdate.builder()
                .config(GuardrailModelConfig.builder().prompt(prompt).build())
                .build();
        try (var response = request(workspace, MODELS_PATH + "/" + modelId).method("PATCH", Entity.json(update))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    private Response postPolicy(Workspace workspace, UUID modelId) {
        var policy = GuardrailPolicy.builder()
                .name("policy-" + randomUUID())
                .rules(List.of(GuardrailPolicyRule.builder()
                        .type(GuardrailType.CUSTOM_CLASSIFIER)
                        .config(JsonUtils.createObjectNode().put("model_id", modelId.toString()))
                        .build()))
                .build();
        return request(workspace, POLICIES_PATH).post(Entity.json(policy));
    }

    private UUID createPolicy(Workspace workspace, UUID modelId) {
        try (var response = postPolicy(workspace, modelId)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    private Response postValidation(Workspace workspace, UUID modelId) {
        var request = GuardrailsValidationRequest.builder()
                .text(TEXT)
                .validations(List.of(ValidationDescriptor.builder()
                        .type(GuardrailType.CUSTOM_CLASSIFIER)
                        .config(JsonUtils.createObjectNode().put("model_id", modelId.toString()))
                        .build()))
                .build();
        return request(workspace, VALIDATIONS_PATH).post(Entity.json(request));
    }

    private GuardrailsValidationResponse validate(Workspace workspace, UUID modelId) {
        try (var response = postValidation(workspace, modelId)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailsValidationResponse.class);
        }
    }

    /** Neither a policy rule nor a check takes the model, for the reason, and opik-inference is not asked. */
    private void assertNotUsable(Workspace workspace, UUID modelId, String reason) {
        // A 400 from the services is Dropwizard's error body, a different class from the API's ErrorMessage
        // of the 409 below with the same simple name, so it is read as text.
        try (var response = postPolicy(workspace, modelId)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(String.class)).contains(reason + ", field 'rules[0].config.model_id'");
        }
        try (var response = postValidation(workspace, modelId)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(String.class))
                    .contains(reason + ", field 'validations[0].config.model_id'");
        }
    }

    private void stubStatus(String... views) {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_STATUS_PATH))
                .willReturn(okJson("{\"runs\":[" + String.join(",", views) + "]}")));
    }

    /** A run's view, {@code fields} being more JSON fields such as {@code "retryable":true}. */
    private static String view(UUID runId, String status, String fields) {
        return "{\"run_id\":\"%s\",\"status\":\"%s\",\"detail\":\"%s\",\"created_at\":\"2026-12-01T10:00:00Z\",%s}"
                .formatted(runId, status, status, fields);
    }

    private void stubDecide(double score) {
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(
                "{\"request_id\":\"req_1\",\"cache_hit\":false,\"latency_ms\":10,"
                        + "\"result\":{\"answers\":{\"0.custom\":{\"type\":\"noul\",\"noul\":%s}}}}"
                                .formatted(score))));
    }

    /**
     * The one decide call since the last one asked the prompt as a noul question answered by the run, and said nothing
     * about where the adapter is: the run id is all that names a fine-tuned model to opik-inference.
     */
    private void verifyDecide(String prompt, UUID runId) {
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(DECIDE_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + INFERENCE_API_KEY))
                .withRequestBody(matchingJsonPath("$.state", equalTo(TEXT)))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].instructions", equalTo(prompt)))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].fine_tuned_model.run_id",
                        equalTo(runId.toString())))
                .withRequestBody(notMatching(".*output_uri.*")));
        wireMock.server().resetRequests();
    }

    private static String datasetKey(Workspace workspace, UUID runId) {
        return "guardrails/%s/datasets/%s/train.jsonl".formatted(workspace.id(), runId);
    }

    private static String datasetUri(Workspace workspace, UUID runId) {
        return "s3://%s/%s".formatted(TRAINING_BUCKET, datasetKey(workspace, runId));
    }

    private String object(String key) {
        try (var object = s3.getObject(GetObjectRequest.builder().bucket(TRAINING_BUCKET).key(key).build())) {
            return new String(object.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private List<String> keys(String bucket, String prefix) {
        return s3.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).build()).contents()
                .stream()
                .map(S3Object::key)
                .toList();
    }

    /** Twenty labelled rows about the topic, half violating. */
    private static String dataset(String topic) {
        return IntStream.range(0, 20)
                .mapToObj(index -> "{\"text\": \"%s %d\", \"label\": \"%s\"}"
                        .formatted(topic, index, index % 2 == 0 ? "yes" : "no"))
                .collect(Collectors.joining("\n"));
    }
}
