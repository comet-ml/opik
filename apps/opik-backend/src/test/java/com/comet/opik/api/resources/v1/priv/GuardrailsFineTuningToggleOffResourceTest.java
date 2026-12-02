package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailModelUpdate;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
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
import org.junit.jupiter.api.DisplayName;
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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guardrails run on this deployment, but serviceToggles.guardrailsFineTuningEnabled is off, as config-test.yml sets it:
 * the models API, and the policy rules and checks that name a model, are 403.
 */
@DisplayName("Guardrails with the fine-tuning toggle off")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailsFineTuningToggleOffResourceTest {

    private static final String RESOURCE_PATH = "%s/v1/private/guardrails/models";
    private static final String API_KEY = randomUUID().toString();
    private static final String WORKSPACE_NAME = randomUUID().toString();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER).join();
        wireMock = WireMockUtils.startWireMock();
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);
        MigrationUtils.runMysqlDbMigration(MYSQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);
        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(List.of(
                                new TestDropwizardAppExtensionUtils.CustomConfig(
                                        "serviceToggles.guardrailsValidationsEnabled", "true"),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl()),
                                new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                        randomUUID().toString())))
                        .build());
    }

    private ClientSupport client;
    // The app's client uses the Grizzly connector, which PATCH needs and which mangles multipart Content-Type headers,
    // so uploads go through a client of their own.
    private Client multipartClient;
    private String baseURI;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        multipartClient = ClientBuilder.newClient().register(MultiPartFeature.class);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, randomUUID().toString(),
                randomUUID().toString());
        AuthTestUtils.mockWorkspaceFeature(wireMock.server(), API_KEY, WORKSPACE_NAME, "guardrails", true);
    }

    @AfterAll
    void tearDownAll() {
        multipartClient.close();
        wireMock.server().stop();
    }

    private Invocation.Builder request(String path) {
        return withCredentials(client.target(RESOURCE_PATH.formatted(baseURI) + path).request());
    }

    private Invocation.Builder upload(String path) {
        return withCredentials(multipartClient.target(RESOURCE_PATH.formatted(baseURI) + path).request());
    }

    private Response postJson(String path, Object body) {
        return withCredentials(client.target(baseURI + path).request()).post(Entity.json(body));
    }

    private Response putJson(String path, Object body) {
        return withCredentials(client.target(baseURI + path).request()).put(Entity.json(body));
    }

    private static Map<String, Object> customClassifier(String key, String value) {
        return Map.of("type", "CUSTOM_CLASSIFIER", "config", Map.of(key, value));
    }

    private static Invocation.Builder withCredentials(Invocation.Builder request) {
        return request
                .header(HttpHeaders.AUTHORIZATION, API_KEY)
                .header(WORKSPACE_HEADER, WORKSPACE_NAME);
    }

    private static Entity<FormDataMultiPart> multipart() {
        var multiPart = new FormDataMultiPart().field("name", randomUUID().toString()).field("description",
                randomUUID().toString());
        multiPart.bodyPart(new FormDataBodyPart("config",
                JsonUtils.writeValueAsString(GuardrailModelConfig.builder().prompt(randomUUID().toString()).build()),
                MediaType.APPLICATION_JSON_TYPE));
        multiPart.bodyPart(new FormDataBodyPart("file",
                new ByteArrayInputStream("{\"text\": \"t\", \"label\": \"yes\"}".getBytes(StandardCharsets.UTF_8)),
                MediaType.APPLICATION_OCTET_STREAM_TYPE));
        return Entity.entity(multiPart, multiPart.getMediaType());
    }

    Stream<Arguments> endpoints() {
        var id = "/" + randomUUID();
        var runId = "/runs/" + randomUUID();
        return Stream.of(
                Arguments.of("create", (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test
                        .upload("").post(multipart())),
                Arguments.of("find",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test.request("").get()),
                Arguments.of("get by id",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test.request(id).get()),
                Arguments.of("update", (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test
                        .request(id).method("PATCH",
                                Entity.json(
                                        GuardrailModelUpdate.builder().description(randomUUID().toString()).build()))),
                Arguments.of("delete",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test.request(id)
                                .delete()),
                Arguments.of("retrain", (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test
                        .upload(id + "/runs").post(multipart())),
                Arguments.of("find runs",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test
                                .request(id + "/runs").get()),
                Arguments.of("get run",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test.request(id + runId)
                                .get()),
                Arguments.of("cancel run",
                        (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) test -> test
                                .request(id + runId + "/cancel").post(Entity.json(""))));
    }

    @Test
    @DisplayName("while the fine-tuning toggle is off, no guardrail model endpoint asks the platform about the organization")
    void noEndpointAsksThePlatformWhileTheToggleIsOff() {
        wireMock.server().resetRequests();
        endpoints().forEach(arguments -> {
            @SuppressWarnings("unchecked")
            var call = (Function<GuardrailsFineTuningToggleOffResourceTest, Response>) arguments.get()[1];
            try (var response = call.apply(this)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        });

        wireMock.server().verify(0, postRequestedFor(urlPathMatching("/opik/workspace-features.*")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("endpoints")
    @DisplayName("every guardrail model endpoint answers 403 while the fine-tuning toggle is off")
    void endpointIsForbiddenWhileTheToggleIsOff(String endpoint,
            Function<GuardrailsFineTuningToggleOffResourceTest, Response> call) {
        try (var response = call.apply(this)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail fine-tuning is not enabled");
        }
    }

    @Test
    @DisplayName("a policy rule naming a model is 403 while the fine-tuning toggle is off; a prompt rule is not")
    void policyRuleNamingAModelIsForbiddenWhileTheToggleIsOff() {
        var modelRule = Map.of("name", randomUUID().toString(),
                "rules", List.of(customClassifier("model_id", randomUUID().toString())));
        try (var response = postJson("/v1/private/guardrails/policies", modelRule)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail fine-tuning is not enabled");
        }

        var promptRule = Map.of("name", randomUUID().toString(),
                "rules", List.of(customClassifier("prompt", "Is the text spam?")));
        String policyId;
        try (var response = postJson("/v1/private/guardrails/policies", promptRule)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            policyId = TestUtils.getIdFromLocation(response.getLocation()).toString();
        }

        // An update is gated as a create is.
        try (var response = putJson("/v1/private/guardrails/policies/" + policyId, modelRule)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail fine-tuning is not enabled");
        }
    }

    @Test
    @DisplayName("a check naming a model is 403 while the fine-tuning toggle is off, before opik-inference is asked")
    void checkNamingAModelIsForbiddenWhileTheToggleIsOff() {
        var request = Map.of("text", "some text",
                "validations", List.of(customClassifier("model_id", randomUUID().toString())));
        try (var response = postJson("/v1/private/guardrails/validations", request)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail fine-tuning is not enabled");
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo("/v1/decide")));
    }
}
