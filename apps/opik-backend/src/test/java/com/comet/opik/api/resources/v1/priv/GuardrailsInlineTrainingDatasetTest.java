package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailModel;
import com.comet.opik.api.GuardrailModelConfig;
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
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.http.HttpStatus;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Training with {@code guardrailsTraining.datasetTransport} INLINE, opik-inference being WireMock: the submit carries
 * the member's rows instead of naming an object, so a deployment whose opik-inference cannot read its storage still
 * trains. The rest of fine-tuning, with the default S3_URI transport, is
 * {@link GuardrailsFineTuningEndToEndTest}.
 */
@DisplayName("Guardrails training with an inline dataset")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailsInlineTrainingDatasetTest {

    private static final String MODELS_PATH = "/v1/private/guardrails/models";
    private static final String TRAINING_RUNS_PATH = "/v1/training/runs";
    private static final String USER = randomUUID().toString();
    private static final String PROMPT = "Does the text promise a refund?";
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
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl()),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                        randomUUID().toString())))
                        .build());
    }

    private ClientSupport client;
    private S3Client s3;
    // The app's client mangles multipart Content-Type headers, so uploads go through a client of their own.
    private Client multipartClient;
    private String baseURI;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.client = client;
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

    @Test
    @DisplayName("the submit carries the rows, names no object, and the file is still stored for a retrain")
    void submitCarriesTheRowsAndNamesNoObject() {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(), workspace.id(),
                USER);
        AuthTestUtils.mockWorkspaceFeature(wireMock.server(), workspace.apiKey(), workspace.name(), "guardrails",
                true);
        wireMock.server().stubFor(post(urlPathEqualTo(TRAINING_RUNS_PATH))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"run_id\":\"{{jsonPath request.body '$.run_id'}}\",\"status\":\"queued\","
                                + "\"created_at\":\"2026-12-01T10:00:00Z\"}")
                        .withTransformers("response-template")));

        var multiPart = new FormDataMultiPart().field("name", "model-" + randomUUID());
        multiPart.bodyPart(new FormDataBodyPart("config",
                JsonUtils.writeValueAsString(GuardrailModelConfig.builder().prompt(PROMPT).build()),
                MediaType.APPLICATION_JSON_TYPE));
        multiPart.bodyPart(new FormDataBodyPart("file",
                new ByteArrayInputStream(DATASET.getBytes(StandardCharsets.UTF_8)),
                MediaType.APPLICATION_OCTET_STREAM_TYPE));
        UUID modelId;
        try (var response = multipartClient.target(baseURI + MODELS_PATH).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .post(Entity.entity(multiPart, multiPart.getMediaType()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            modelId = TestUtils.getIdFromLocation(response.getLocation());
        }

        // Every row of the file, the member's own field with it, and nothing of this deployment's storage named.
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(TRAINING_RUNS_PATH))
                .withRequestBody(matchingJsonPath("$.org_id", equalTo(workspace.id())))
                .withRequestBody(matchingJsonPath("$.dataset",
                        equalToJson("[%s]".formatted(String.join(",", DATASET.lines().toList())))))
                .withRequestBody(matchingJsonPath("$.question.instructions", equalTo(PROMPT)))
                .withRequestBody(notMatching(".*dataset_uri.*")));

        // The rows are still this deployment's own file, which a retrain of the model and a member's download read.
        GuardrailModel model;
        try (var response = client.target(baseURI + MODELS_PATH + "/" + modelId).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            model = response.readEntity(GuardrailModel.class);
        }
        var key = "guardrails/%s/datasets/%s/train.jsonl".formatted(workspace.id(), model.latestRun().id());
        assertThat(object(key).lines()).containsExactlyElementsOf(DATASET.lines().toList());
    }

    private record Workspace(String apiKey, String name, String id) {
    }

    private String object(String key) {
        var request = GetObjectRequest.builder().bucket(MinIOContainerUtils.MINIO_BUCKET).key(key).build();
        try (var object = s3.getObject(request)) {
            return new String(object.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
