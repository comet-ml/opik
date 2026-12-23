package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.GuardrailExecutionScope;
import com.comet.opik.api.GuardrailModel;
import com.comet.opik.api.GuardrailModel.GuardrailModelPage;
import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailModelUpdate;
import com.comet.opik.api.GuardrailPolicy;
import com.comet.opik.api.GuardrailPolicyRule;
import com.comet.opik.api.GuardrailTrainingRun;
import com.comet.opik.api.GuardrailTrainingRun.GuardrailTrainingRunPage;
import com.comet.opik.api.GuardrailTrainingRunStatus;
import com.comet.opik.api.GuardrailType;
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
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.GuardrailPolicyDAO;
import com.comet.opik.domain.GuardrailTrainingService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.GuardrailTrainingRunStatus.CANCELLED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.COMPLETED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.FAILED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.QUEUED;
import static com.comet.opik.api.GuardrailTrainingRunStatus.RUNNING;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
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

@DisplayName("Guardrail Models Resource Test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailModelsResourceTest {

    private static final String RESOURCE_PATH = "%s/v1/private/guardrails/models";
    private static final String USER = randomUUID().toString();
    private static final String VALID_DATASET = dataset(10, 10);
    private static final String TRAINING_RUNS_PATH = "/v1/training/runs";
    private static final String TRAINING_RUNS_STATUS_PATH = "/v1/training/runs/status";
    private static final String BUCKET = MinIOContainerUtils.MINIO_BUCKET;
    private static final String NOT_FOUND_BODY = "{\"error\":{\"code\":\"not_found\",\"message\":\"no such run\",\"retryable\":false}}";
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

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
                                // opik-inference is WireMock: the training runs calls are stubbed per test.
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl()),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                        randomUUID().toString()),
                                // A call opik-inference does not answer gives up within a test's patience.
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "guardrailsTraining.callDeadline", "3s")))
                        .build());
    }

    private ClientSupport client;
    private GuardrailTrainingService trainingService;
    private S3Client s3;
    // The app's client uses the Grizzly connector, which PATCH needs and which mangles multipart Content-Type headers,
    // so uploads go through a client of their own.
    private Client multipartClient;
    private String baseURI;
    private TransactionTemplate template;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate template, GuardrailTrainingService trainingService) {
        this.trainingService = trainingService;
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(minioUrl))
                .forcePathStyle(true)
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials
                        .create(MinIOContainerUtils.MINIO_USER, MinIOContainerUtils.MINIO_PASSWORD)))
                .build();
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        multipartClient = ClientBuilder.newClient().register(MultiPartFeature.class);
        // Writes go through the app's TransactionTemplate, because a handle borrowed outside one can be a pooled
        // connection an earlier read-only transaction left read-only.
        this.template = template;
    }

    @AfterAll
    void tearDownAll() {
        multipartClient.close();
        s3.close();
        wireMock.server().stop();
    }

    /**
     * opik-inference as the tests start: a submit accepts any run as queued, the status call knows no run, and a cancel
     * finds none. A test that needs more stubs it after; a later stub wins.
     */
    @BeforeEach
    void stubOpikInference() {
        wireMock.server().resetAll();
        stubSubmit();
        stubStatus();
        wireMock.server().stubFor(post(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/cancel"))
                .willReturn(aResponse().withStatus(404)
                        .withHeader("Content-Type", "application/json")
                        .withBody(NOT_FOUND_BODY)));
        // An adapter delete finds nothing to remove: the same answer as for one that removed the files.
        wireMock.server().stubFor(WireMock.delete(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/adapter"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{request.pathSegments.[3]}}\",\"files\":0}")
                        .withTransformers("response-template")));
    }

    private void stubSubmit() {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{jsonPath request.body '$.run_id'}}\",\"status\":\"queued\","
                                + "\"detail\":\"waiting in the queue\",\"created_at\":\"2026-12-01T10:00:00Z\"}")
                        .withTransformers("response-template")));
    }

    private void stubStatus(String... views) {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_STATUS_PATH))
                .willReturn(okJson("{\"runs\":[" + String.join(",", views) + "]}")));
    }

    /** A run's view, {@code fields} being more JSON fields such as {@code "retryable":true}. */
    private static String view(UUID runId, String status, String fields) {
        return "{\"run_id\":\"%s\",\"status\":\"%s\",\"detail\":\"%s\",\"created_at\":\"2026-12-01T10:00:00Z\"%s}"
                .formatted(runId, status, status, fields.isBlank() ? "" : "," + fields);
    }

    private static String datasetKey(Workspace workspace, UUID runId) {
        return "guardrails/%s/datasets/%s/train.jsonl".formatted(workspace.id(), runId);
    }

    private String object(String key) {
        try (var object = s3.getObject(GetObjectRequest.builder().bucket(BUCKET).key(key).build())) {
            return new String(object.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private List<String> keys(String prefix) {
        return s3.listObjectsV2(ListObjectsV2Request.builder().bucket(BUCKET).prefix(prefix).build()).contents()
                .stream()
                .map(S3Object::key)
                .toList();
    }

    private record Workspace(String apiKey, String name, String id) {
    }

    private Workspace newWorkspace() {
        return newWorkspace(true);
    }

    private Workspace newWorkspace(boolean guardrailsEnabled) {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(), workspace.id(),
                USER);
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/workspace-features"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(workspace.apiKey()))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspace.name())))
                .willReturn(okJson("{\"workspaceName\":\"%s\",\"features\":{\"guardrails\":%s}}"
                        .formatted(workspace.name(), guardrailsEnabled))));
        return workspace;
    }

    private static String dataset(int yes, int no) {
        return Stream.concat(
                IntStream.range(0, yes).mapToObj(index -> "{\"text\": \"violating %d\", \"label\": \"yes\"}"
                        .formatted(index)),
                IntStream.range(0, no).mapToObj(index -> "{\"text\": \"fine %d\", \"label\": \"no\"}"
                        .formatted(index)))
                .collect(Collectors.joining("\n"));
    }

    private static String newName() {
        return "model-" + randomUUID();
    }

    private Invocation.Builder request(Workspace workspace, String path) {
        return request(workspace, client.target(RESOURCE_PATH.formatted(baseURI) + path));
    }

    private Invocation.Builder upload(Workspace workspace, String path) {
        return request(workspace, multipartClient.target(RESOURCE_PATH.formatted(baseURI) + path));
    }

    private Invocation.Builder request(Workspace workspace, WebTarget target) {
        return target.request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
    }

    /** Each part only when given, so a request can leave one out. */
    private static Entity<FormDataMultiPart> multipart(String name, String description, GuardrailModelConfig config,
            String dataset) {
        var multiPart = new FormDataMultiPart();
        if (name != null) {
            multiPart.field("name", name);
        }
        if (description != null) {
            multiPart.field("description", description);
        }
        if (config != null) {
            multiPart.bodyPart(new FormDataBodyPart("config", JsonUtils.writeValueAsString(config),
                    MediaType.APPLICATION_JSON_TYPE));
        }
        if (dataset != null) {
            multiPart.bodyPart(new FormDataBodyPart("file",
                    new ByteArrayInputStream(dataset.getBytes(StandardCharsets.UTF_8)),
                    MediaType.APPLICATION_OCTET_STREAM_TYPE));
        }
        return Entity.entity(multiPart, multiPart.getMediaType());
    }

    /**
     * A body written by hand, so the config part can go without a Content-Type, as a browser's FormData and curl -F
     * send a text part. An empty configContentType leaves the header out.
     */
    private static Entity<byte[]> rawMultipart(String name, String configContentType, String config) {
        var boundary = randomUUID().toString();
        var configHeader = configContentType.isEmpty() ? "" : "Content-Type: %s\r\n".formatted(configContentType);
        var body = """
                --%1$s\r
                Content-Disposition: form-data; name="name"\r
                \r
                %2$s\r
                --%1$s\r
                Content-Disposition: form-data; name="config"\r
                %3$s\r
                %4$s\r
                --%1$s\r
                Content-Disposition: form-data; name="file"; filename="data.jsonl"\r
                Content-Type: application/octet-stream\r
                \r
                %5$s\r
                --%1$s--\r
                """.formatted(boundary, name, configHeader, config, VALID_DATASET);
        return Entity.entity(body.getBytes(StandardCharsets.UTF_8), "multipart/form-data; boundary=" + boundary);
    }

    /** A config as a client sends it, with no version. */
    private static GuardrailModelConfig configFor(String name) {
        return GuardrailModelConfig.builder().prompt("Does the text break the rule " + name + "?").build();
    }

    /** The config as it is read back, with the version the server sets. */
    private static GuardrailModelConfig stored(GuardrailModelConfig config) {
        return config.toBuilder().version(GuardrailModelConfig.VERSION).build();
    }

    private Response postModel(Workspace workspace, String name, String description, GuardrailModelConfig config,
            String dataset) {
        return upload(workspace, "").post(multipart(name, description, config, dataset));
    }

    private UUID created(Response response) {
        assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
        assertThat(response.hasEntity()).isFalse();
        return TestUtils.getIdFromLocation(response.getLocation());
    }

    private UUID create(Workspace workspace, String name) {
        try (var response = postModel(workspace, name, "Flags " + name, configFor(name), VALID_DATASET)) {
            return created(response);
        }
    }

    private GuardrailModel get(Workspace workspace, UUID id) {
        try (var response = request(workspace, "/" + id).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailModel.class);
        }
    }

    private int getStatus(Workspace workspace, String path) {
        try (var response = request(workspace, path).get()) {
            return response.getStatus();
        }
    }

    private GuardrailModelPage find(Workspace workspace, Function<WebTarget, WebTarget> query) {
        try (var response = request(workspace, query.apply(client.target(RESOURCE_PATH.formatted(baseURI))))
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailModelPage.class);
        }
    }

    private Response postRun(Workspace workspace, UUID modelId, String dataset) {
        return upload(workspace, "/" + modelId + "/runs").post(multipart(null, null, null, dataset));
    }

    private UUID retrain(Workspace workspace, UUID modelId) {
        try (var response = postRun(workspace, modelId, VALID_DATASET)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            return TestUtils.getIdFromLocation(response.getLocation());
        }
    }

    private GuardrailTrainingRun getRun(Workspace workspace, UUID modelId, UUID runId) {
        try (var response = request(workspace, "/" + modelId + "/runs/" + runId).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailTrainingRun.class);
        }
    }

    private GuardrailTrainingRunPage getRuns(Workspace workspace, UUID modelId, int page, int size) {
        var target = client.target(RESOURCE_PATH.formatted(baseURI) + "/" + modelId + "/runs")
                .queryParam("page", page)
                .queryParam("size", size);
        try (var response = request(workspace, target).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailTrainingRunPage.class);
        }
    }

    private Response cancel(Workspace workspace, UUID modelId, UUID runId) {
        return request(workspace, "/" + modelId + "/runs/" + runId + "/cancel").post(Entity.json(""));
    }

    private void cancelLatestRun(Workspace workspace, UUID modelId) {
        try (var response = cancel(workspace, modelId, get(workspace, modelId).latestRun().id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    /**
     * Moves the run to the status in MySQL, as its job will once training runs on opik-inference: the API itself only
     * queues and cancels runs.
     */
    /** The row's last write moved past the grace period, so the next poll acts on the run if it is not reported. */
    /** The run is older than the accept deadline, and was last written then. */
    private void pastAcceptDeadline(GuardrailTrainingRun run) {
        int updated = template.inTransaction(WRITE, handle -> handle
                .createUpdate("UPDATE guardrail_training_runs SET created_at = TIMESTAMPADD(DAY, -4, NOW(6)), "
                        + "last_updated_at = TIMESTAMPADD(DAY, -4, NOW(6)) WHERE id = :id")
                .bind("id", run.id().toString())
                .execute());
        assertThat(updated).isOne();
    }

    private void pastGrace(GuardrailTrainingRun run) {
        int updated = template.inTransaction(WRITE, handle -> handle
                .createUpdate("UPDATE guardrail_training_runs SET last_updated_at = TIMESTAMPADD(HOUR, -1, NOW(6)) "
                        + "WHERE id = :id")
                .bind("id", run.id().toString())
                .execute());
        assertThat(updated).isOne();
    }

    private GuardrailTrainingRun move(Workspace workspace, GuardrailTrainingRun run,
            GuardrailTrainingRunStatus status) {
        int updated = template.inTransaction(WRITE, handle -> handle
                .createUpdate("UPDATE guardrail_training_runs SET status = :status WHERE id = :id")
                .bind("status", status.name())
                .bind("id", run.id().toString())
                .execute());
        assertThat(updated).isOne();
        return getRun(workspace, run.modelId(), run.id());
    }

    private static GuardrailTrainingRun queuedRun(UUID modelId) {
        return GuardrailTrainingRun.builder()
                .modelId(modelId)
                .status(QUEUED)
                .attempt(1)
                .createdBy(USER)
                .lastUpdatedBy(USER)
                .build();
    }

    private static void assertErrors(Response response, int status, String... errors) {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(new ErrorMessage(List.of(errors)));
    }

    /** Writes a policy rule that uses the model, in the workspace. */
    /**
     * A policy rule of the workspace naming a model, written directly: the policies API refuses another workspace's
     * model, and the delete guard has to hold even for a rule that slipped past it.
     */
    private void useInPolicyDirectly(Workspace workspace, UUID modelId) {
        var policy = GuardrailPolicy.builder()
                .id(ID_GENERATOR.generateId())
                .name(randomUUID().toString())
                .executionScope(GuardrailExecutionScope.ON_REQUEST)
                .build();
        template.inTransaction(WRITE, handle -> {
            var policies = handle.attach(GuardrailPolicyDAO.class);
            policies.save(policy, workspace.id(), USER);
            policies.saveRules(List.of(ID_GENERATOR.generateId()), policy.id(),
                    List.of(GuardrailType.CUSTOM_CLASSIFIER),
                    List.of(JsonUtils.createObjectNode().put("model_id", modelId.toString())), USER);
            return null;
        });
    }

    /** A policy rule that names the model, through the policies API: it takes a model with a completed run. */
    private void useInPolicy(Workspace workspace, UUID modelId) {
        move(workspace, get(workspace, modelId).latestRun(), COMPLETED);
        var policy = GuardrailPolicy.builder()
                .name(randomUUID().toString())
                .rules(List.of(GuardrailPolicyRule.builder()
                        .type(GuardrailType.CUSTOM_CLASSIFIER)
                        .config(JsonUtils.createObjectNode().put("model_id", modelId.toString()))
                        .build()))
                .build();
        try (var response = request(workspace, client.target(baseURI + "/v1/private/guardrails/policies"))
                .post(Entity.json(policy))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
        }
    }

    /** One endpoint, called on a model and a run that may not exist. */
    private record Call(String name, String path, boolean upload, Function<Invocation.Builder, Response> send) {
        @Override
        public String toString() {
            return name;
        }
    }

    Stream<Call> reads() {
        var id = "/%s".formatted(ID_GENERATOR.generateId());
        var runId = ID_GENERATOR.generateId();
        return Stream.of(
                new Call("list", "", false, Invocation.Builder::get),
                new Call("get", id, false, Invocation.Builder::get),
                new Call("list runs", "%s/runs".formatted(id), false, Invocation.Builder::get),
                new Call("get run", "%s/runs/%s".formatted(id, runId), false, Invocation.Builder::get),
                new Call("download dataset", "%s/runs/%s/dataset".formatted(id, runId), false,
                        Invocation.Builder::get));
    }

    Stream<Call> writes() {
        var id = "/" + randomUUID();
        return Stream.of(
                new Call("create", "", true, builder -> builder.post(
                        multipart(newName(), randomUUID().toString(), configFor(newName()), VALID_DATASET))),
                new Call("update", id, false, builder -> builder.method("PATCH",
                        Entity.json(GuardrailModelUpdate.builder().description(randomUUID().toString()).build()))),
                new Call("delete", id, false, Invocation.Builder::delete),
                new Call("delete batch", "/delete", false,
                        builder -> builder.post(Entity.json(new BatchDelete(Set.of(randomUUID()))))),
                new Call("retrain", id + "/runs", true,
                        builder -> builder.post(multipart(null, null, null, VALID_DATASET))),
                new Call("cancel run", id + "/runs/" + randomUUID() + "/cancel", false,
                        builder -> builder.post(Entity.json(""))));
    }

    private Response send(Workspace workspace, Call call) {
        return call.send().apply(call.upload() ? upload(workspace, call.path()) : request(workspace, call.path()));
    }

    @Test
    @DisplayName("A model is created with its first run queued, and read with it")
    void createAndGet() {
        var workspace = newWorkspace();
        // Not ASCII: form fields arrive without a charset, as browsers send them.
        var name = "Naïve résumé check " + randomUUID();

        var id = create(workspace, name);

        var runs = getRuns(workspace, id, 1, 10);
        assertThat(runs.content()).hasSize(1);
        var firstRun = runs.content().getFirst();
        assertThat(firstRun)
                .usingRecursiveComparison()
                .ignoringFields("id", "createdAt", "lastUpdatedAt", "metadata")
                .isEqualTo(queuedRun(id));
        var model = get(workspace, id);
        assertThat(model)
                .usingRecursiveComparison()
                .ignoringFields("createdAt", "lastUpdatedAt")
                .isEqualTo(GuardrailModel.builder()
                        .id(id)
                        .name(name)
                        .description("Flags " + name)
                        .config(stored(configFor(name)))
                        .latestRun(firstRun)
                        .createdBy(USER)
                        .lastUpdatedBy(USER)
                        .build());
    }

    @Test
    @DisplayName("A model needs no description, and a blank one counts as none")
    void createWithoutDescription() {
        var workspace = newWorkspace();
        var name = newName();
        var otherName = newName();

        UUID id;
        try (var response = postModel(workspace, name, null, configFor(name), VALID_DATASET)) {
            id = created(response);
        }
        // A form sends an empty field for an empty input.
        UUID otherId;
        try (var response = postModel(workspace, otherName, " ", configFor(otherName), VALID_DATASET)) {
            otherId = created(response);
        }

        var model = get(workspace, id);
        assertThat(model)
                .usingRecursiveComparison()
                .ignoringFields("createdAt", "lastUpdatedAt")
                .isEqualTo(GuardrailModel.builder()
                        .id(id)
                        .name(name)
                        .config(stored(configFor(name)))
                        .latestRun(model.latestRun())
                        .createdBy(USER)
                        .lastUpdatedBy(USER)
                        .build());
        assertThat(get(workspace, otherId).description()).isNull();
    }

    // None and text/plain are what browsers and curl send for a text part; application/json is what the SDKs send.
    Stream<Arguments> configContentTypes() {
        return Stream.of(Arguments.of(""), Arguments.of("text/plain"), Arguments.of("application/json"));
    }

    @ParameterizedTest(name = "Content-Type [{0}]")
    @MethodSource("configContentTypes")
    @DisplayName("The config part is read as JSON whatever its Content-Type, as browsers and curl send it with none")
    void createWhenConfigPartIsNotTypedAsJson(String configContentType) {
        var workspace = newWorkspace();
        var name = newName();

        UUID id;
        try (var response = upload(workspace, "").post(
                rawMultipart(name, configContentType, JsonUtils.writeValueAsString(configFor(name))))) {
            id = created(response);
        }

        assertThat(get(workspace, id).config()).isEqualTo(stored(configFor(name)));
    }

    @ParameterizedTest(name = "Content-Type [{0}]")
    @MethodSource("configContentTypes")
    @DisplayName("A config part that is not JSON is a 400 naming the part, whatever its Content-Type, and nothing is created")
    void createWhenConfigPartIsNotJsonReturnsBadRequest(String configContentType) {
        var workspace = newWorkspace();

        try (var response = upload(workspace, "").post(
                rawMultipart(newName(), configContentType, "Is the text spam?"))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Unable to process the config part as JSON, error 'Unrecognized token 'Is': was"
                            + " expecting (JSON String, Number (or 'NaN'/'+INF'/'-INF'), Array, Object or token"
                            + " 'null', 'true' or 'false')'");
        }

        assertThat(find(workspace, target -> target).total()).isZero();
    }

    Stream<Arguments> invalidDatasets() {
        var tooLongText = "x".repeat(12_001);
        return Stream.of(
                Arguments.of("a line that is not JSON", dataset(10, 10) + "\nnot json",
                        List.of("Line 21: not valid JSON. Each line must be its own JSON object, for example {\"text\": \"...\", \"label\": \"yes\"}.")),
                Arguments.of("a label other than yes or no",
                        dataset(10, 10) + "\n{\"text\": \"t\", \"label\": \"maybe\"}",
                        List.of("Line 21: \"label\" must be \"yes\" or \"no\", where yes means the text violates the rule.")),
                Arguments.of("a text that is too long",
                        dataset(10, 10) + "\n{\"text\": \"%s\", \"label\": \"no\"}".formatted(tooLongText),
                        List.of("Line 21: \"text\" is longer than 12,000 characters.")),
                Arguments.of("too few rows", dataset(5, 5),
                        List.of("The file has 10 valid rows; it needs 20 to 5,000.")),
                Arguments.of("too few rows of one label", dataset(18, 4),
                        List.of("The file has 4 rows labelled \"no\"; it needs at least 5 of each label.")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDatasets")
    @DisplayName("Invalid training data is a 400 listing its problems, and nothing is created")
    void createWhenDatasetInvalidReturnsBadRequest(String scenario, String dataset, List<String> errors) {
        var workspace = newWorkspace();

        var name = newName();
        try (var response = postModel(workspace, name, randomUUID().toString(), configFor(name), dataset)) {
            assertErrors(response, HttpStatus.SC_BAD_REQUEST, errors.toArray(String[]::new));
        }

        assertThat(find(workspace, target -> target).total()).isZero();
    }

    @Test
    @DisplayName("A name the workspace has, ignoring case, is a 409, and nothing is created")
    void createWhenNameTakenReturnsConflict() {
        var workspace = newWorkspace();
        var name = newName();
        create(workspace, name);

        try (var response = postModel(workspace, name.toUpperCase(), randomUUID().toString(), configFor(name),
                VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_CONFLICT, "Guardrail model already exists");
        }

        assertThat(find(workspace, target -> target).total()).isOne();
    }

    @Test
    @DisplayName("A model without a name or a config, or with a blank prompt, is not created")
    void createWhenNameOrConfigMissingIsRejected() {
        var workspace = newWorkspace();
        var name = newName();

        try (var response = postModel(workspace, null, randomUUID().toString(), configFor(name), VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "The request body name must not be blank");
        }
        try (var response = postModel(workspace, name, randomUUID().toString(), null, VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "The request body config must not be null");
        }
        try (var response = postModel(workspace, name, randomUUID().toString(),
                GuardrailModelConfig.builder().prompt(" ").build(),
                VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "prompt must not be blank");
        }

        assertThat(find(workspace, target -> target).total()).isZero();
    }

    @Test
    @DisplayName("A name, a description or a prompt at its maximum length is accepted, one character longer is a 422")
    void createWhenAtMaxLength() {
        var workspace = newWorkspace();
        var name = "n".repeat(GuardrailModel.NAME_MAX_LENGTH);
        var description = "d".repeat(GuardrailModel.DESCRIPTION_MAX_LENGTH);
        var prompt = "p".repeat(GuardrailModelConfig.PROMPT_MAX_LENGTH);

        try (var response = postModel(workspace, name + "n", randomUUID().toString(), configFor(name),
                VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY,
                    "The request body name cannot exceed 255 characters");
        }
        try (var response = postModel(workspace, randomUUID().toString(), description + "d", configFor(name),
                VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY,
                    "The request body description cannot exceed 1000 characters");
        }
        try (var response = postModel(workspace, randomUUID().toString(), description,
                GuardrailModelConfig.builder().prompt(prompt + "p").build(), VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "prompt cannot exceed 10000 characters");
        }
        UUID id;
        try (var response = postModel(workspace, name, description,
                GuardrailModelConfig.builder().prompt(prompt).build(),
                VALID_DATASET)) {
            id = created(response);
        }

        var model = get(workspace, id);
        assertThat(model.name()).isEqualTo(name);
        assertThat(model.description()).isEqualTo(description);
        assertThat(model.config()).isEqualTo(stored(GuardrailModelConfig.builder().prompt(prompt).build()));
        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(description + "d").build()))) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "description cannot exceed 1000 characters");
        }
        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder()
                        .config(GuardrailModelConfig.builder().prompt(prompt + "p").build()).build()))) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY,
                    "config.prompt cannot exceed 10000 characters");
        }
    }

    @Test
    @DisplayName("The page filters by a usable model, its latest run's status and a partial name, and sorts")
    void find() {
        var workspace = newWorkspace();
        var suffix = randomUUID().toString();
        var usableId = create(workspace, "a-" + suffix);
        move(workspace, get(workspace, usableId).latestRun(), COMPLETED);
        var trainingId = create(workspace, "b-" + suffix);
        var usable = get(workspace, usableId);
        var training = get(workspace, trainingId);

        var page = find(workspace, target -> target.queryParam("sorting",
                TestUtils.toURLEncodedQueryParam(List.of(new SortingField("name", Direction.DESC)))));

        assertThat(page).isEqualTo(GuardrailModelPage.builder()
                .content(List.of(training, usable))
                .page(1)
                .size(2)
                .total(2)
                .sortableBy(List.of("name", "created_at", "last_updated_at"))
                .build());
        assertThat(usable.servingRun()).isEqualTo(usable.latestRun());
        assertThat(usable.servingRun().status()).isEqualTo(COMPLETED);
        assertThat(training.servingRun()).isNull();
        assertThat(find(workspace, target -> target.queryParam("usable_only", true)).content())
                .containsExactly(usable);
        assertThat(find(workspace, target -> target.queryParam("latest_run_status", "queued")).content())
                .containsExactly(training);
        assertThat(find(workspace, target -> target.queryParam("name", "B-" + suffix.substring(0, 8).toUpperCase()))
                .content())
                .containsExactly(training);
        assertThat(find(newWorkspace(), target -> target).total()).isZero();
    }

    @Test
    @DisplayName("A model and its runs are found in their own workspace only")
    void getWhenAnotherWorkspaceReturnsNotFound() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        var other = newWorkspace();
        assertThat(getStatus(other, "/" + id)).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(other, "/" + id + "/runs")).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(other, "/" + id + "/runs/" + run.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        try (var response = cancel(other, id, run.id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }

        assertThat(getRun(workspace, id, run.id())).isEqualTo(run);
    }

    @Test
    @DisplayName("The description and the config are updated separately, a blank description removes it; a blank prompt or an unknown model is refused")
    void update() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var model = get(workspace, id);
        var description = randomUUID().toString();
        // The server sets the version, whatever the request says.
        var config = configFor(newName()).toBuilder().version(GuardrailModelConfig.VERSION + 1).build();

        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(description).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(get(workspace, id))
                .usingRecursiveComparison()
                .ignoringFields("lastUpdatedAt")
                .isEqualTo(model.toBuilder().description(description).build());
        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().config(config).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(get(workspace, id))
                .usingRecursiveComparison()
                .ignoringFields("lastUpdatedAt")
                .isEqualTo(model.toBuilder().description(description).config(stored(config)).build());
        // A form sends an empty field for a cleared input.
        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(" ").build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(get(workspace, id))
                .usingRecursiveComparison()
                .ignoringFields("lastUpdatedAt")
                .isEqualTo(model.toBuilder().description(null).config(stored(config)).build());

        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().config(GuardrailModelConfig.builder().prompt(" ").build())
                        .build()))) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "config.prompt must not be blank");
        }
        try (var response = request(workspace, "/" + randomUUID()).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(description).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
    }

    @ParameterizedTest(name = "body {0}")
    @MethodSource("updatesSettingNothing")
    @DisplayName("An update that sets neither the description nor the config is a 422, and changes nothing")
    void updateWhenNothingSetIsRejected(Map<String, String> body) {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var model = get(workspace, id);

        try (var response = request(workspace, "/" + id).method("PATCH", Entity.json(body))) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY,
                    "anyFieldSet description or config must be set");
        }

        assertThat(get(workspace, id)).isEqualTo(model);
    }

    Stream<Arguments> updatesSettingNothing() {
        // A misspelled key is dropped, as unknown keys are, which leaves the update as empty as {}.
        return Stream.of(Arguments.of(Map.of()), Arguments.of(Map.of("descripton", "A note")));
    }

    @Test
    @DisplayName("Create stores the dataset under the run and submits the run, whose view the row records")
    void createStoresTheDatasetAndSubmitsTheRun() {
        var workspace = newWorkspace();
        var name = newName();

        var id = create(workspace, name);

        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.metadata().path("layout").asInt()).isEqualTo(1);
        assertThat(run.metadata().path("dataset_run_id").asText()).isEqualTo(run.id().toString());
        assertThat(run.metadata().path("submitted_at").asText()).isNotBlank();
        assertThat(run.metadata().path("detail").asText()).isEqualTo("waiting in the queue");
        // The file as the trainer reads it: the rows, one per line.
        assertThat(object(datasetKey(workspace, run.id()))).isEqualTo(VALID_DATASET + "\n");
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.org_id", equalTo(workspace.id())))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString())))
                .withRequestBody(matchingJsonPath("$.dataset_uri",
                        equalTo("s3://" + BUCKET + "/" + datasetKey(workspace, run.id()))))
                // Where the adapter goes is opik-inference's; the question is the prompt as a check asks it.
                .withRequestBody(notMatching(".*output_uri.*"))
                .withRequestBody(matchingJsonPath("$.question.type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.question.instructions", equalTo(configFor(name).prompt())))
                .withRequestBody(notMatching(".*\"config\".*")));
    }

    @Test
    @DisplayName("A submit that fails leaves the run queued, and the poll submits it again under the same run id")
    void createWhenSubmitFailsThePollSubmitsAgain() {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(503)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"overloaded\",\"message\":\"busy\",\"retryable\":true}}")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.metadata().has("submitted_at")).isFalse();

        stubSubmit();
        wireMock.server().resetRequests();
        pastGrace(run);
        trainingService.poll();

        var submitted = getRun(workspace, id, run.id());
        assertThat(submitted.status()).isEqualTo(QUEUED);
        assertThat(submitted.metadata().path("submitted_at").asText()).isNotBlank();
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("A submit opik-inference refuses for good fails the run with its reason; the poll leaves it, a retrain is allowed")
    void createWhenSubmitIsRefusedTheRunFails() {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"invalid_request\","
                        + "\"message\":\"dataset_uri: outside the training prefixes\",\"retryable\":false}}")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(FAILED);
        assertThat(run.statusMessage())
                .isEqualTo("Refused by opik-inference: dataset_uri: outside the training prefixes");
        assertThat(run.metadata().path("retryable").asBoolean()).isFalse();
        assertThat(run.finishedAt()).isNotNull();
        // Nothing will train on it; the file stays for people to download, until the model goes.
        assertThat(keys(datasetKey(workspace, run.id()))).isNotEmpty();

        stubSubmit();
        wireMock.server().resetRequests();
        pastGrace(run);
        trainingService.poll();
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
        assertThat(getRun(workspace, id, run.id()).status()).isEqualTo(FAILED);

        // Nothing is in flight, so the model can be trained again.
        var second = retrain(workspace, id);
        assertThat(getRun(workspace, id, second).status()).isEqualTo(QUEUED);
    }

    @Test
    @DisplayName("A queued run opik-inference has not accepted within the accept deadline fails for good, its dataset freed, and the model can be trained again")
    void pollFailsAQueuedRunNotAcceptedWithinTheDeadline() {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(401)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"unauthorized\",\"message\":\"unknown credential\","
                        + "\"retryable\":false}}")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.metadata().has("submitted_at")).isFalse();

        // Earlier tests' runs past the grace period are submitted again by this poll, not the one counted below.
        stubSubmit();
        trainingService.poll();
        wireMock.server().resetRequests();
        pastAcceptDeadline(run);

        assertThat(trainingService.poll()).isOne();

        var failed = getRun(workspace, id, run.id());
        assertThat(failed.status()).isEqualTo(FAILED);
        assertThat(failed.statusMessage()).isEqualTo("Not accepted by opik-inference within 3 days");
        assertThat(failed.metadata().path("retryable").asBoolean()).isFalse();
        assertThat(failed.finishedAt()).isNotNull();
        assertThat(keys(datasetKey(workspace, run.id()))).isNotEmpty();
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));

        var second = retrain(workspace, id);
        assertThat(getRun(workspace, id, second).status()).isEqualTo(QUEUED);
    }

    @Test
    @DisplayName("A run opik-inference accepted and then stopped reporting is submitted again however old it is")
    void pollResubmitsAnAcceptedRunHoweverOld() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.metadata().path("submitted_at").asText()).isNotBlank();

        wireMock.server().resetRequests();
        pastAcceptDeadline(run);
        trainingService.poll();

        assertThat(getRun(workspace, id, run.id()).status()).isEqualTo(QUEUED);
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("A submit the cell does not authorize leaves the run queued with its dataset; the poll submits it again once the credential works")
    void createWhenSubmitIsNotAuthorizedTheRunStaysQueued() {
        // This deployment's credential is refused: about this side, never about the run.
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(401)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"unauthorized\",\"message\":\"unknown credential\","
                        + "\"retryable\":false}}")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.statusMessage()).isNull();
        assertThat(run.metadata().has("submitted_at")).isFalse();
        assertThat(object(datasetKey(workspace, run.id()))).isEqualTo(VALID_DATASET + "\n");

        stubSubmit();
        wireMock.server().resetRequests();
        pastGrace(run);
        trainingService.poll();

        var submitted = getRun(workspace, id, run.id());
        assertThat(submitted.status()).isEqualTo(QUEUED);
        assertThat(submitted.metadata().path("submitted_at").asText()).isNotBlank();
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("A submit answered with a redirect, this side's own verdict, leaves the run queued with its dataset")
    void createWhenSubmitIsRedirectedTheRunStaysQueued() {
        // Not followed, and no answer about the run: an inference.url to fix on this side.
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(302)
                .withHeader("Location", "https://example.invalid/login")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.metadata().has("submitted_at")).isFalse();
        assertThat(object(datasetKey(workspace, run.id()))).isEqualTo(VALID_DATASET + "\n");
    }

    @Test
    @DisplayName("A submit that gets no answer in time leaves the run queued: opik-inference may have taken it, and the poll submits it again")
    void createWhenSubmitTimesOutTheRunStaysQueued() {
        // Longer than the call deadline: the client gives up before this answer arrives.
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH)).willReturn(aResponse().withStatus(202)
                .withFixedDelay(10_000)
                .withHeader("Content-Type", "application/json")
                .withBody("{}")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.statusMessage()).isNull();
        assertThat(run.finishedAt()).isNull();
        assertThat(run.metadata().has("submitted_at")).isFalse();
        assertThat(object(datasetKey(workspace, run.id()))).isEqualTo(VALID_DATASET + "\n");

        stubSubmit();
        wireMock.server().resetRequests();
        pastGrace(run);
        trainingService.poll();

        var submitted = getRun(workspace, id, run.id());
        assertThat(submitted.status()).isEqualTo(QUEUED);
        assertThat(submitted.metadata().path("submitted_at").asText()).isNotBlank();
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("The poll follows a run to its end: running, then completed with its metrics, the model's serving run")
    void pollFollowsTheRunToCompletion() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        stubStatus(view(run.id(), "running", "\"started_at\":\"2026-12-01T10:03:00Z\""));
        trainingService.poll();

        var running = getRun(workspace, id, run.id());
        assertThat(running.status()).isEqualTo(RUNNING);
        assertThat(running.finishedAt()).isNull();
        assertThat(running.metadata().path("started_at").asText()).isEqualTo("2026-12-01T10:03:00Z");
        assertThat(running.metadata().path("submitted_at").asText()).isNotBlank();

        stubStatus(view(run.id(), "completed", "\"started_at\":\"2026-12-01T10:03:00Z\","
                + "\"finished_at\":\"2026-12-01T10:20:00Z\",\"epochs_completed\":3,\"partial\":false,"
                + "\"metrics\":{\"rows\":20,\"rows_yes\":10,\"train_loss\":0.12,"
                + "\"holdout\":{\"rows\":4,\"precision\":1.0,\"recall\":0.5,\"f1\":0.667,\"accuracy\":0.75},"
                + "\"baseline\":{\"rows\":4,\"accuracy\":0.5}}"));
        trainingService.poll();

        var completed = getRun(workspace, id, run.id());
        assertThat(completed.status()).isEqualTo(COMPLETED);
        assertThat(completed.statusMessage()).isNull();
        assertThat(completed.finishedAt()).isEqualTo(Instant.parse("2026-12-01T10:20:00Z"));
        assertThat(completed.metadata().path("epochs_completed").asInt()).isEqualTo(3);
        assertThat(completed.metadata().path("partial").asBoolean()).isFalse();
        assertThat(completed.metadata().path("metrics").path("holdout").path("f1").asDouble()).isEqualTo(0.667);
        assertThat(completed.metadata().path("metrics").path("baseline").path("accuracy").asDouble()).isEqualTo(0.5);
        var model = get(workspace, id);
        assertThat(model.servingRun()).isEqualTo(completed);
        assertThat(model.latestRun()).isEqualTo(completed);
        // Trained: the adapter is opik-inference's; the dataset stays for people to download, until the model goes.
        assertThat(keys(datasetKey(workspace, run.id()))).isNotEmpty();

        // Ended, so the poll asks nothing more about it, whatever other tests' runs it still follows.
        wireMock.server().resetRequests();
        trainingService.poll();
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_STATUS_PATH))
                .withRequestBody(matchingJsonPath("$.run_ids[?(@ == '%s')]".formatted(run.id()))));
    }

    @Test
    @DisplayName("A retryable failure is trained again as attempt 2 on the same dataset; the last attempt's failure stays")
    void pollRetriesARetryableFailureOnce() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var first = get(workspace, id).latestRun();

        stubStatus(view(first.id(), "failed",
                "\"failure_reason\":\"fake-fail-transient: the machine went away\",\"retryable\":true,"
                        + "\"started_at\":\"2026-12-01T10:03:00Z\",\"finished_at\":\"2026-12-01T10:05:00Z\""));
        wireMock.server().resetRequests();
        trainingService.poll();

        var failed = getRun(workspace, id, first.id());
        assertThat(failed.status()).isEqualTo(FAILED);
        assertThat(failed.statusMessage()).isEqualTo("fake-fail-transient: the machine went away");
        assertThat(failed.finishedAt()).isEqualTo(Instant.parse("2026-12-01T10:05:00Z"));
        assertThat(failed.metadata().path("retryable").asBoolean()).isTrue();
        var model = get(workspace, id);
        assertThat(model.servingRun()).isNull();
        var second = model.latestRun();
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.status()).isEqualTo(QUEUED);
        assertThat(second.metadata().path("dataset_run_id").asText()).isEqualTo(first.id().toString());
        assertThat(second.metadata().path("submitted_at").asText()).isNotBlank();
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(second.id().toString())))
                .withRequestBody(matchingJsonPath("$.dataset_uri",
                        equalTo("s3://" + BUCKET + "/" + datasetKey(workspace, first.id())))));
        assertThat(object(datasetKey(workspace, first.id()))).isEqualTo(VALID_DATASET + "\n");

        // The second attempt is the last one: its failure is not trained again. The dataset stays, for people to
        // download, until the model goes.
        stubStatus(view(second.id(), "failed", "\"failure_reason\":\"fake-fail-transient\",\"retryable\":true"));
        trainingService.poll();
        assertThat(get(workspace, id).latestRun().status()).isEqualTo(FAILED);
        assertThat(getRuns(workspace, id, 1, 10).total()).isEqualTo(2);
        assertThat(keys("guardrails/%s/".formatted(workspace.id()))).containsExactly(datasetKey(workspace, first.id()));
    }

    @Test
    @DisplayName("A failure that is not retryable is not trained again")
    void pollDoesNotRetryANonRetryableFailure() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        stubStatus(view(run.id(), "failed", "\"failure_reason\":\"fake-fail-data: bad rows\",\"retryable\":false"));
        trainingService.poll();

        var failed = get(workspace, id).latestRun();
        assertThat(failed.id()).isEqualTo(run.id());
        assertThat(failed.status()).isEqualTo(FAILED);
        assertThat(failed.statusMessage()).isEqualTo("fake-fail-data: bad rows");
        assertThat(getRuns(workspace, id, 1, 10).total()).isOne();
        assertThat(keys(datasetKey(workspace, run.id()))).isNotEmpty();
    }

    @Test
    @DisplayName("A running run opik-inference stops reporting is failed as lost, and trained again")
    void pollFailsALostRunAndTrainsAgain() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = move(workspace, get(workspace, id).latestRun(), RUNNING);

        // The default status stub knows no run.
        pastGrace(run);
        trainingService.poll();

        var lost = getRun(workspace, id, run.id());
        assertThat(lost.status()).isEqualTo(FAILED);
        assertThat(lost.statusMessage()).isEqualTo("Lost by opik-inference: it stopped reporting the run");
        assertThat(lost.finishedAt()).isNotNull();
        assertThat(lost.metadata().path("retryable").asBoolean()).isTrue();
        var second = get(workspace, id).latestRun();
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.status()).isEqualTo(QUEUED);
        assertThat(object(datasetKey(workspace, run.id()))).isEqualTo(VALID_DATASET + "\n");
    }

    @Test
    @DisplayName("A queued run opik-inference does not know is submitted again")
    void pollSubmitsAgainAQueuedRunOpikInferenceDoesNotKnow() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        // Within the grace period a submit may be under way: left alone.
        wireMock.server().resetRequests();
        trainingService.poll();
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH)));

        pastGrace(run);
        trainingService.poll();

        assertThat(getRun(workspace, id, run.id()).status()).isEqualTo(QUEUED);
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("A status call that fails writes nothing")
    void pollWhenStatusCallFailsWritesNothing() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_STATUS_PATH)).willReturn(aResponse()
                .withStatus(503)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"overloaded\",\"message\":\"busy\",\"retryable\":true}}")));

        assertThat(trainingService.poll()).isZero();

        assertThat(getRun(workspace, id, run.id())).isEqualTo(run);
    }

    @Test
    @DisplayName("A run reported with a status this side does not know is left as it is, and the other runs move")
    void pollLeavesARunReportedWithAnUnknownStatus() {
        var workspace = newWorkspace();
        var unknownModel = create(workspace, newName());
        var unknown = get(workspace, unknownModel).latestRun();
        var completedModel = create(workspace, newName());
        var completed = get(workspace, completedModel).latestRun();
        // Earlier tests' runs past the grace period are submitted again by this poll, not the one counted below.
        trainingService.poll();
        stubStatus(view(unknown.id(), "paused", ""), view(completed.id(), "completed", ""));

        assertThat(trainingService.poll()).isOne();

        assertThat(getRun(workspace, unknownModel, unknown.id())).isEqualTo(unknown);
        assertThat(getRun(workspace, completedModel, completed.id()).status()).isEqualTo(COMPLETED);
    }

    @Test
    @DisplayName("A submit answered with a status this side does not know leaves the run queued, not cancelled; the poll follows it")
    void createWhenSubmitAnswersAnUnknownStatusTheRunStaysQueued() {
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{jsonPath request.body '$.run_id'}}\",\"status\":\"paused\"}")
                        .withTransformers("response-template")));
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        assertThat(run.status()).isEqualTo(QUEUED);
        assertThat(run.metadata().has("submitted_at")).isFalse();
        wireMock.server().verify(0, postRequestedFor(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/cancel")));

        // Reported, so it is not submitted again past the grace period, whatever its status.
        stubStatus(view(run.id(), "paused", ""));
        pastGrace(run);
        var graced = getRun(workspace, id, run.id());
        trainingService.poll();
        assertThat(getRun(workspace, id, run.id())).isEqualTo(graced);

        stubStatus(view(run.id(), "running", ""));
        trainingService.poll();
        assertThat(getRun(workspace, id, run.id()).status()).isEqualTo(RUNNING);
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.run_id", equalTo(run.id().toString()))));
    }

    @Test
    @DisplayName("A cancel tells opik-inference; a run it never had is cancelled here all the same")
    void cancelTellsOpikInference() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH + "/" + run.id() + "/cancel"))
                .willReturn(okJson(view(run.id(), "cancelled", ""))));

        try (var response = cancel(workspace, id, run.id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        assertThat(getRun(workspace, id, run.id()).status()).isEqualTo(CANCELLED);
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH + "/" + run.id() + "/cancel")));
        assertThat(keys(datasetKey(workspace, run.id()))).isNotEmpty();

        // opik-inference never had this one (the default stub's 404), which changes nothing here.
        var otherId = create(workspace, newName());
        cancelLatestRun(workspace, otherId);
        assertThat(get(workspace, otherId).latestRun().status()).isEqualTo(CANCELLED);
    }

    @Test
    @DisplayName("Deleting a model removes its runs' datasets here and their adapters on opik-inference")
    void deleteRemovesTheFiles() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var first = get(workspace, id).latestRun().id();
        // Ended by a plain write, so its dataset stays, as one a failed delete left behind would.
        move(workspace, getRun(workspace, id, first), COMPLETED);
        var second = retrain(workspace, id);
        assertThat(keys("guardrails/%s/".formatted(workspace.id())))
                .containsExactlyInAnyOrder(datasetKey(workspace, first), datasetKey(workspace, second));
        wireMock.server().resetRequests();

        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        assertThat(keys("guardrails/%s/".formatted(workspace.id()))).isEmpty();
        // The adapters are opik-inference's: one delete per run, which cancels a run still training itself.
        for (var runId : List.of(first, second)) {
            wireMock.server().verify(1,
                    deleteRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH + "/" + runId + "/adapter")));
        }
        wireMock.server().verify(0, postRequestedFor(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/cancel")));
    }

    @Test
    @DisplayName("A model is deleted with its runs; deleting it again does nothing")
    void delete() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var runId = get(workspace, id).latestRun().id();

        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        assertThat(getStatus(workspace, "/" + id)).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, "/" + id + "/runs/" + runId)).isEqualTo(HttpStatus.SC_NOT_FOUND);
        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    @Test
    @DisplayName("A model a policy rule uses cannot be deleted")
    void deleteWhenReferencedReturnsConflict() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        useInPolicy(workspace, id);
        var model = get(workspace, id);

        try (var response = request(workspace, "/" + id).delete()) {
            assertErrors(response, HttpStatus.SC_CONFLICT,
                    "Guardrail model is used by a policy rule, id '%s'".formatted(id));
        }

        assertThat(get(workspace, id)).isEqualTo(model);
    }

    @Test
    @DisplayName("A retrain is a 409 while a run is in flight; once it ends, a new run serves after the completed one")
    void retrain() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());

        try (var response = postRun(workspace, id, VALID_DATASET)) {
            assertErrors(response, HttpStatus.SC_CONFLICT, "Guardrail model has a training run in flight");
        }

        var completed = move(workspace, get(workspace, id).latestRun(), COMPLETED);
        var runId = retrain(workspace, id);

        var run = getRun(workspace, id, runId);
        assertThat(run)
                .usingRecursiveComparison()
                .ignoringFields("id", "createdAt", "lastUpdatedAt", "metadata")
                .isEqualTo(queuedRun(id));
        var model = get(workspace, id);
        assertThat(model.servingRun()).isEqualTo(completed);
        assertThat(model.latestRun()).isEqualTo(run);
        try (var response = postRun(workspace, randomUUID(), VALID_DATASET)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
    }

    @Test
    @DisplayName("Invalid training data on a retrain is a 400, and no run is started")
    void retrainWhenDatasetInvalidReturnsBadRequest() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        cancelLatestRun(workspace, id);

        try (var response = postRun(workspace, id, dataset(18, 4))) {
            assertErrors(response, HttpStatus.SC_BAD_REQUEST,
                    "The file has 4 rows labelled \"no\"; it needs at least 5 of each label.");
        }

        assertThat(getRuns(workspace, id, 1, 10).total()).isOne();
    }

    @Test
    @DisplayName("Of several retrains at once, one starts a run and the others are a 409")
    void retrainWhenConcurrentStartsOneRun() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        cancelLatestRun(workspace, id);
        int retrains = 5;

        List<Integer> statuses;
        try (var executor = Executors.newFixedThreadPool(retrains)) {
            var responses = IntStream.range(0, retrains)
                    .mapToObj(index -> CompletableFuture.supplyAsync(() -> {
                        try (var response = postRun(workspace, id, VALID_DATASET)) {
                            return response.getStatus();
                        }
                    }, executor))
                    .toList();
            statuses = responses.stream().map(CompletableFuture::join).toList();
        }

        assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.SC_CREATED, HttpStatus.SC_CONFLICT,
                HttpStatus.SC_CONFLICT, HttpStatus.SC_CONFLICT, HttpStatus.SC_CONFLICT);
        assertThat(getRuns(workspace, id, 1, 10).total()).isEqualTo(2);
    }

    @Test
    @DisplayName("A model's runs page newest first")
    void findRuns() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var first = get(workspace, id).latestRun().id();
        cancelLatestRun(workspace, id);
        var second = retrain(workspace, id);
        cancelLatestRun(workspace, id);
        var third = retrain(workspace, id);
        var newestFirst = Stream.of(third, second, first).map(runId -> getRun(workspace, id, runId)).toList();

        assertThat(getRuns(workspace, id, 1, 2)).isEqualTo(GuardrailTrainingRunPage.builder()
                .content(newestFirst.subList(0, 2))
                .page(1)
                .size(2)
                .total(3)
                .build());
        assertThat(getRuns(workspace, id, 2, 2)).isEqualTo(GuardrailTrainingRunPage.builder()
                .content(newestFirst.subList(2, 3))
                .page(2)
                .size(1)
                .total(3)
                .build());
    }

    @ParameterizedTest
    @EnumSource(value = GuardrailTrainingRunStatus.class, names = {"QUEUED", "RUNNING"})
    @DisplayName("A run in flight is cancelled with who cancelled it and when; cancelling it again changes nothing")
    void cancelInFlight(GuardrailTrainingRunStatus status) {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var queued = get(workspace, id).latestRun();
        var run = status == QUEUED ? queued : move(workspace, queued, status);

        try (var response = cancel(workspace, id, run.id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        var cancelled = getRun(workspace, id, run.id());
        assertThat(cancelled.finishedAt()).isNotNull();
        assertThat(cancelled)
                .usingRecursiveComparison()
                .ignoringFields("finishedAt", "lastUpdatedAt")
                .isEqualTo(run.toBuilder()
                        .status(CANCELLED)
                        .statusMessage("Cancelled by " + USER)
                        .lastUpdatedBy(USER)
                        .build());
        try (var response = cancel(workspace, id, run.id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(getRun(workspace, id, run.id())).isEqualTo(cancelled);
    }

    @ParameterizedTest
    @EnumSource(value = GuardrailTrainingRunStatus.class, names = {"COMPLETED", "FAILED"})
    @DisplayName("A run that has completed or failed is not cancelled")
    void cancelWhenEndedReturnsConflict(GuardrailTrainingRunStatus status) {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = move(workspace, get(workspace, id).latestRun(), status);

        try (var response = cancel(workspace, id, run.id())) {
            assertErrors(response, HttpStatus.SC_CONFLICT, "Guardrail training run has already ended");
        }

        assertThat(getRun(workspace, id, run.id())).isEqualTo(run);
    }

    @Test
    @DisplayName("A run is read and cancelled under its own model only")
    void runOfAnotherModelReturnsNotFound() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var otherId = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        assertThat(getStatus(workspace, "/" + otherId + "/runs/" + run.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        try (var response = cancel(workspace, otherId, run.id())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        assertThat(getStatus(workspace, "/" + id + "/runs/" + randomUUID())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        try (var response = cancel(workspace, id, randomUUID())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }

        assertThat(getRun(workspace, id, run.id())).isEqualTo(run);
    }

    @Test
    @DisplayName("The page lists newest first by default, sorts by its dates, ignores an unknown sort field, and pages")
    void findOrderAndPages() {
        var workspace = newWorkspace();
        var firstId = create(workspace, newName());
        var secondId = create(workspace, newName());
        var thirdId = create(workspace, newName());
        try (var response = request(workspace, "/" + firstId).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(randomUUID().toString()).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        var first = get(workspace, firstId);
        var second = get(workspace, secondId);
        var third = get(workspace, thirdId);
        Function<List<SortingField>, Function<WebTarget, WebTarget>> sortedBy = sorting -> target -> target
                .queryParam("sorting", TestUtils.toURLEncodedQueryParam(sorting));

        assertThat(find(workspace, target -> target).content()).containsExactly(third, second, first);
        assertThat(find(workspace, target -> target.queryParam("page", 2).queryParam("size", 2)))
                .isEqualTo(GuardrailModelPage.builder()
                        .content(List.of(first))
                        .page(2)
                        .size(1)
                        .total(3)
                        .sortableBy(List.of("name", "created_at", "last_updated_at"))
                        .build());
        assertThat(find(workspace, sortedBy.apply(List.of(new SortingField("created_at", Direction.ASC))))
                .content())
                .containsExactly(first, second, third);
        assertThat(find(workspace, sortedBy.apply(List.of(new SortingField("last_updated_at", Direction.DESC))))
                .content())
                .containsExactly(first, third, second);
        assertThat(find(workspace, sortedBy.apply(List.of(new SortingField("unknown", Direction.ASC)))).content())
                .containsExactly(third, second, first);
        try (var response = request(workspace,
                client.target(RESOURCE_PATH.formatted(baseURI)).queryParam("sorting", "not json")).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
        }
    }

    @Test
    @DisplayName("LIKE wildcards in the name filter match only themselves")
    void findWhenNameHasWildcards() {
        var workspace = newWorkspace();
        var underscored = get(workspace, create(workspace, "with_underscore-" + randomUUID()));
        create(workspace, "plain-" + randomUUID());

        assertThat(find(workspace, target -> target.queryParam("name", "_")).content()).containsExactly(underscored);
        assertThat(find(workspace, target -> target.queryParam("name", "%")).total()).isZero();
    }

    @Test
    @DisplayName("A page or a size below 1 is a 400, for models and for runs")
    void findWhenPageOrSizeBelowOneIsRejected() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());

        Stream.of("", "/" + id + "/runs").forEach(path -> Stream.of("page", "size").forEach(parameter -> {
            var target = client.target(RESOURCE_PATH.formatted(baseURI) + path).queryParam(parameter, 0);
            try (var response = request(workspace, target).get()) {
                assertErrors(response, HttpStatus.SC_BAD_REQUEST,
                        "query param %s must be greater than or equal to 1".formatted(parameter));
            }
        }));
    }

    @Test
    @DisplayName("A create or a retrain without a file is a 422, and creates nothing")
    void createOrRetrainWithoutFileIsRejected() {
        var workspace = newWorkspace();
        var name = newName();

        try (var response = postModel(workspace, name, randomUUID().toString(), configFor(name), null)) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "The request body must not be null");
        }
        assertThat(find(workspace, target -> target).total()).isZero();

        var id = create(workspace, newName());
        cancelLatestRun(workspace, id);
        var run = new FormDataMultiPart().field("note", randomUUID().toString());
        try (var response = upload(workspace, "/" + id + "/runs").post(Entity.entity(run, run.getMediaType()))) {
            assertErrors(response, HttpStatus.SC_UNPROCESSABLE_ENTITY, "The request body must not be null");
        }
        assertThat(getRuns(workspace, id, 1, 10).total()).isOne();
    }

    @Test
    @DisplayName("A failed retrain leaves the completed run serving, is the model's latest status, and can be retrained")
    void retrainWhenLatestRunFailed() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var completed = move(workspace, get(workspace, id).latestRun(), COMPLETED);
        var failed = move(workspace, getRun(workspace, id, retrain(workspace, id)), FAILED);

        var model = get(workspace, id);
        assertThat(model.servingRun()).isEqualTo(completed);
        assertThat(model.latestRun()).isEqualTo(failed);
        assertThat(find(workspace, target -> target.queryParam("latest_run_status", "failed")).content())
                .containsExactly(model);
        assertThat(find(workspace, target -> target.queryParam("usable_only", true)).content())
                .containsExactly(model);

        var runId = retrain(workspace, id);
        assertThat(get(workspace, id).latestRun()).isEqualTo(getRun(workspace, id, runId));
    }

    @Test
    @DisplayName("A delete leaves another workspace's model alone, and a rule in another workspace does not hold one")
    void deleteWhenAnotherWorkspace() {
        var workspace = newWorkspace();
        var other = newWorkspace();
        var otherModel = get(other, create(other, newName()));
        var id = create(workspace, newName());
        useInPolicyDirectly(other, id);

        try (var response = request(workspace, "/" + otherModel.id()).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(get(other, otherModel.id())).isEqualTo(otherModel);

        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(getStatus(workspace, "/" + id)).isEqualTo(HttpStatus.SC_NOT_FOUND);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource({"reads", "writes"})
    @DisplayName("A workspace whose organization does not have guardrails gets 403 on every endpoint")
    void whenGuardrailsNotEnabledForOrganizationReturnsForbidden(Call call) {
        var workspace = newWorkspace(false);

        try (var response = send(workspace, call)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrails is available on the Enterprise plan");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("writes")
    @DisplayName("Every write needs the guardrail policy update permission")
    void writeWithoutGuardrailPolicyUpdatePermissionIsForbidden(Call call) {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_UPDATE.getValue());

        try (var response = send(workspace, call)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("reads")
    @DisplayName("Every read needs the guardrail policy view permission")
    void readWithoutGuardrailPolicyViewPermissionIsForbidden(Call call) {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_VIEW.getValue());

        try (var response = send(workspace, call)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    @Test
    @DisplayName("A member without the guardrail policy update permission reads models, runs and datasets")
    void readWithoutGuardrailPolicyUpdatePermissionIsAllowed() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var runId = get(workspace, id).latestRun().id();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_UPDATE.getValue());

        assertThat(Stream.of("", "/" + id, "/" + id + "/runs", "/" + id + "/runs/" + runId,
                "/" + id + "/runs/" + runId + "/dataset").map(path -> getStatus(workspace, path)))
                .containsOnly(HttpStatus.SC_OK);
    }

    @Test
    @DisplayName("Writing a model does not need the workspace settings permission")
    void writeWithoutWorkspaceSettingsPermissionIsAllowed() {
        // A Write member: denied workspace settings, granted everything else.
        var workspace = newWorkspace();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE.getValue());

        var id = create(workspace, newName());
        try (var response = request(workspace, "/" + id).method("PATCH",
                Entity.json(GuardrailModelUpdate.builder().description(randomUUID().toString()).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    @Test
    @DisplayName("A browser session is checked with its own session cookie")
    void sessionCallerIsCheckedWithItsSessionCookie() {
        var sessionToken = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        // AuthTestUtils' session stub answers without a workspace name, which the platform does return.
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth-session"))
                .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, randomUUID().toString(),
                        workspaceName, null))));
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/workspace-features-session"))
                .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .willReturn(okJson("{\"workspaceName\":\"%s\",\"features\":{\"guardrails\":true}}"
                        .formatted(workspaceName))));

        try (var response = client.target(RESOURCE_PATH.formatted(baseURI))
                .request()
                .cookie(SESSION_COOKIE, sessionToken)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
        }
    }

    @Test
    @DisplayName("A run records what its dataset holds and serves the file for download")
    void datasetIsRecordedAndDownloadable() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        var dataset = run.metadata().path("dataset");
        assertThat(dataset.path("rows").asInt()).isEqualTo(20);
        assertThat(dataset.path("rows_yes").asInt()).isEqualTo(10);
        assertThat(dataset.path("rows_no").asInt()).isEqualTo(10);
        var stored = object(datasetKey(workspace, run.id()));
        assertThat(stored).isEqualTo(VALID_DATASET + "\n");
        assertThat(dataset.path("bytes").asLong()).isEqualTo(stored.getBytes(StandardCharsets.UTF_8).length);

        try (var response = request(workspace, "/" + id + "/runs/" + run.id() + "/dataset").get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            assertThat(response.getMediaType()).isEqualTo(MediaType.valueOf("application/x-ndjson"));
            assertThat(response.getHeaderString(HttpHeaders.CONTENT_DISPOSITION))
                    .isEqualTo("attachment; filename=\"train-" + run.id() + ".jsonl\"");
            assertThat(response.readEntity(String.class)).isEqualTo(stored);
        }
    }

    @Test
    @DisplayName("An attempt after the first carries its dataset's stats and serves the file it trains on")
    void aRetryCarriesTheDatasetAndServesTheSameFile() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var first = get(workspace, id).latestRun();

        stubStatus(view(first.id(), "failed", "\"failure_reason\":\"fake-fail-transient\",\"retryable\":true"));
        trainingService.poll();

        var second = get(workspace, id).latestRun();
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.metadata().path("dataset_run_id").asText()).isEqualTo(first.id().toString());
        assertThat(second.metadata().path("dataset")).isEqualTo(first.metadata().path("dataset"));
        // No file of its own: it trains on, and serves, the first attempt's.
        assertThat(keys(datasetKey(workspace, second.id()))).isEmpty();
        try (var response = request(workspace, "/" + id + "/runs/" + second.id() + "/dataset").get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            assertThat(response.readEntity(String.class)).isEqualTo(object(datasetKey(workspace, first.id())));
        }
    }

    @Test
    @DisplayName("Downloading the dataset of a run that is not the model's, whose file is gone, or whose model is gone, is a 404")
    void downloadWhenMissing() {
        var workspace = newWorkspace();
        var id = create(workspace, newName());
        var other = create(workspace, newName());
        var run = get(workspace, id).latestRun();

        assertThat(getStatus(workspace, "/" + other + "/runs/" + run.id() + "/dataset"))
                .isEqualTo(HttpStatus.SC_NOT_FOUND);

        s3.deleteObject(DeleteObjectRequest.builder().bucket(BUCKET).key(datasetKey(workspace, run.id())).build());
        try (var response = request(workspace, "/" + id + "/runs/" + run.id() + "/dataset").get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Training run dataset not found");
        }

        cancelLatestRun(workspace, id);
        try (var response = request(workspace, "/" + id).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(getStatus(workspace, "/" + id + "/runs/" + run.id() + "/dataset"))
                .isEqualTo(HttpStatus.SC_NOT_FOUND);
    }

    @Test
    @DisplayName("Deleting models by id removes the workspace's, with their runs and files, all or none: a model a policy rule uses stops the whole call")
    void deleteBatch() {
        var workspace = newWorkspace();
        var otherWorkspace = newWorkspace();
        var first = create(workspace, newName());
        var second = create(workspace, newName());
        var kept = create(workspace, newName());
        var used = create(workspace, newName());
        useInPolicy(workspace, used);
        var elsewhere = create(otherWorkspace, newName());
        var firstRun = get(workspace, first).latestRun().id();
        var keptRun = get(workspace, kept).latestRun().id();

        try (var response = request(workspace, "/delete").post(Entity.json(new BatchDelete(Set.of(first, used))))) {
            assertErrors(response, HttpStatus.SC_CONFLICT,
                    "Guardrail model is used by a policy rule, id '%s'".formatted(used));
        }
        assertThat(getStatus(workspace, "/" + first)).isEqualTo(HttpStatus.SC_OK);

        wireMock.server().resetRequests();
        try (var response = request(workspace, "/delete")
                .post(Entity.json(new BatchDelete(Set.of(first, second, elsewhere, randomUUID()))))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        assertThat(getStatus(workspace, "/" + first)).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, "/" + second)).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, "/" + kept)).isEqualTo(HttpStatus.SC_OK);
        assertThat(getStatus(workspace, "/" + used)).isEqualTo(HttpStatus.SC_OK);
        assertThat(get(otherWorkspace, elsewhere).id()).isEqualTo(elsewhere);
        assertThat(keys(datasetKey(workspace, firstRun))).isEmpty();
        assertThat(keys(datasetKey(workspace, keptRun))).isNotEmpty();
        // The deleted models' runs had their adapters deleted on opik-inference, the others left alone.
        wireMock.server().verify(2, deleteRequestedFor(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/adapter")));
        wireMock.server().verify(0, postRequestedFor(urlPathMatching(TRAINING_RUNS_PATH + "/[^/]+/cancel")));
    }
}
