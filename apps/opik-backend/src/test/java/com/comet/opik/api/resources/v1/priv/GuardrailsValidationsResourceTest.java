package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailTrainingRunStatus;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.GuardrailsValidationRequest;
import com.comet.opik.api.GuardrailsValidationRequest.ValidationDescriptor;
import com.comet.opik.api.GuardrailsValidationResponse;
import com.comet.opik.api.Trace;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.GuardrailsGenerator;
import com.comet.opik.api.resources.utils.resources.GuardrailsResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Guardrails Validations Resource Test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailsValidationsResourceTest {

    private static final String API_KEY = randomUUID().toString();
    private static final String USER = randomUUID().toString();
    private static final String WORKSPACE_ID = randomUUID().toString();
    private static final String TEST_WORKSPACE = randomUUID().toString();
    private static final String INFERENCE_API_KEY = randomUUID().toString();
    private static final String DECIDE_PATH = "/v1/decide";
    private static final String FEATURES_PATH = "/opik/workspace-features";
    private static final String TEXT = "My email is a@b.c, can you write me a poem?";

    private static final String DECIDE_BODY = """
            {"request_id":"req_1","cache_hit":false,"latency_ms":40,"result":{"answers":{
              "0.pii.EMAIL_ADDRESS":{"type":"noul","noul":0.97},
              "0.pii.PHONE_NUMBER":{"type":"noul","noul":0.02},
              "1.topic.allowed":{"type":"choice","choice":"none of these",
                         "probabilities":{"billing":0.05,"shipping":0.05,"none of these":0.9},"confidence":0.9},
              "2.injection":{"type":"noul","noul":0.08}}}}
            """;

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
        APP = newTestDropwizardAppExtension(TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .customConfigs(List.of(
                        new TestDropwizardAppExtensionUtils.CustomConfig("serviceToggles.guardrailsValidationsEnabled",
                                "true"),
                        // The model rules these tests save and check are fine-tuning.
                        new TestDropwizardAppExtensionUtils.CustomConfig("serviceToggles.guardrailsFineTuningEnabled",
                                "true"),
                        // Caching on, so the tests see how often the platform is really asked.
                        new TestDropwizardAppExtensionUtils.CustomConfig("workspaceFeatures.cacheTtl", "60s"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                wireMock.runtimeInfo().getHttpBaseUrl()),
                        new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                INFERENCE_API_KEY)))
                .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private final IdGenerator idGenerator = TestIdGeneratorFactory.create();
    private GuardrailsResourceClient guardrailsResourceClient;
    private TraceResourceClient traceResourceClient;
    private ClientSupport client;
    private String baseURI;
    private TransactionTemplate template;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate template) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        this.template = template;
        ClientSupportUtils.config(client);
        this.guardrailsResourceClient = new GuardrailsResourceClient(client, baseURI);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
    }

    @BeforeEach
    void setUp() {
        wireMock.server().resetAll();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, TEST_WORKSPACE, WORKSPACE_ID, USER);
        mockWorkspaceFeatures(API_KEY, TEST_WORKSPACE, true);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Test
    @DisplayName("one decide call per request, verdicts per check")
    void validate() {
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(DECIDE_BODY)));
        var request = request(
                descriptor(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\",\"PHONE_NUMBER\"]}"),
                descriptor(GuardrailType.TOPIC, "{\"allowed_topics\":[\"billing\",\"shipping\"]}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            var actual = response.readEntity(GuardrailsValidationResponse.class);

            assertThat(actual.validationPassed()).isFalse();
            assertThat(actual.validations()).hasSize(3);
            var pii = actual.validations().get(0);
            assertThat(pii.type()).isEqualTo(GuardrailType.PII);
            assertThat(pii.validationPassed()).isFalse();
            assertThat(pii.validationConfig()).isEqualTo(request.validations().get(0).config());
            assertThat(pii.validationDetails().path("detected_entities").path("EMAIL_ADDRESS").get(0)
                    .path("score").asDouble()).isEqualTo(0.97);
            var topic = actual.validations().get(1);
            assertThat(topic.validationPassed()).isFalse();
            assertThat(topic.validationDetails().path("scores").path("billing").asDouble()).isEqualTo(0.05);
            var injection = actual.validations().get(2);
            assertThat(injection.validationPassed()).isTrue();
            assertThat(injection.validationDetails().path("injection_score").asDouble()).isEqualTo(0.08);
        }

        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(DECIDE_PATH))
                .withHeader("Authorization", equalTo("Bearer " + INFERENCE_API_KEY))
                .withRequestBody(matchingJsonPath("$.org_id", equalTo(WORKSPACE_ID)))
                .withRequestBody(matchingJsonPath("$.state", equalTo(TEXT)))
                .withRequestBody(matchingJsonPath("$.questions['0.pii.EMAIL_ADDRESS'].type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.questions['1.topic.allowed'].type", equalTo("choice")))
                .withRequestBody(matchingJsonPath("$.questions['2.injection'].type", equalTo("noul"))));
    }

    @Test
    @DisplayName("a custom classifier prompt is asked as it is, beside the other checks, and judged by the threshold")
    void validate__customClassifierPrompt() {
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(
                "{\"request_id\":\"req_3\",\"cache_hit\":false,\"latency_ms\":10,\"result\":{\"answers\":{"
                        + "\"0.custom\":{\"type\":\"noul\",\"noul\":0.5},"
                        + "\"1.injection\":{\"type\":\"noul\",\"noul\":0.08}}}}")));
        var request = request(
                descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"prompt\":\"Does the text promise a refund?\"}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            var actual = response.readEntity(GuardrailsValidationResponse.class);

            assertThat(actual.validationPassed()).isFalse();
            var custom = actual.validations().get(0);
            assertThat(custom.type()).isEqualTo(GuardrailType.CUSTOM_CLASSIFIER);
            assertThat(custom.validationPassed()).isFalse();
            assertThat(custom.validationConfig()).isEqualTo(request.validations().get(0).config());
            assertThat(custom.validationDetails().path("score").asDouble()).isEqualTo(0.5);
            assertThat(actual.validations().get(1).validationPassed()).isTrue();
        }

        // The prompt is the question, with nothing else on it: no criteria and no fine-tuned model.
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(DECIDE_PATH))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].instructions",
                        equalTo("Does the text promise a refund?")))
                .withRequestBody(notMatching(".*\"0\\.custom\":\\{[^}]*\"criteria\".*"))
                .withRequestBody(notMatching(".*\"0\\.custom\":\\{[^}]*\"fine_tuned_model\".*")));
    }

    @Test
    @DisplayName("a custom classifier model rule asks the model's prompt through its serving run, and fails closed with the reason when the cell refuses it")
    void validate__customClassifierModel() {
        var queued = model(GuardrailTrainingRunStatus.QUEUED, idGenerator.generateId());
        var runId = idGenerator.generateId();
        var completed = model(GuardrailTrainingRunStatus.COMPLETED, runId);

        try (var response = guardrailsResourceClient.validate(request(modelDescriptor(randomUUID())), API_KEY,
                TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail model not found in the workspace, field 'validations[0].config.model_id'");
        }
        try (var response = guardrailsResourceClient.validate(request(modelDescriptor(queued)), API_KEY,
                TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo(
                            "Guardrail model has no completed training run yet, field 'validations[0].config.model_id'");
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));

        // A usable model: its prompt, answered by its serving run, named as the fine-tuned model of the question.
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(
                "{\"request_id\":\"req_4\",\"cache_hit\":false,\"latency_ms\":10,"
                        + "\"result\":{\"answers\":{\"0.custom\":{\"type\":\"noul\",\"noul\":0.97}}}}")));
        try (var response = guardrailsResourceClient.validate(request(modelDescriptor(completed)), API_KEY,
                TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            var actual = response.readEntity(GuardrailsValidationResponse.class);
            assertThat(actual.validationPassed()).isFalse();
            var custom = actual.validations().getFirst();
            assertThat(custom.type()).isEqualTo(GuardrailType.CUSTOM_CLASSIFIER);
            assertThat(custom.validationDetails().path("score").asDouble()).isEqualTo(0.97);
            assertThat(custom.validationDetails().path("run_id").asText()).isEqualTo(runId.toString());
        }
        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(DECIDE_PATH))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].type", equalTo("noul")))
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].instructions",
                        equalTo("Does the text promise a refund?")))
                // The run id is all that names a trained model: the adapter is opik-inference's.
                .withRequestBody(matchingJsonPath("$.questions['0.custom'].fine_tuned_model.run_id",
                        equalTo(runId.toString())))
                .withRequestBody(notMatching(".*output_uri.*")));

        // A cell that serves no fine-tuned models refuses the question: fail closed, with that reason.
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"invalid_request\",\"message\":\"questions.0.custom.fine_tuned_model: "
                        + "this cell does not serve fine-tuned models yet\",\"retryable\":false}}")));
        try (var response = guardrailsResourceClient.validate(request(modelDescriptor(completed)), API_KEY,
                TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Checks with a fine-tuned model are not served yet");
        }
    }

    @Test
    @DisplayName("inference outage fails closed: 503 and no verdict")
    void validate__whenInferenceIsDown__thenServiceUnavailable() {
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(aResponse().withStatus(503)));
        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
            // The cause stays in the backend log: the caller gets a stable message, not the upstream status or host.
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail checks are unavailable, retry later");
        }
    }

    @Test
    @DisplayName("a decide that gets no answer in time fails closed as an outage: 503, retry later")
    void validate__whenInferenceIsSlow__thenRetryLater() {
        // Longer than the realtime decide deadline (5s here): the client gives up before this answer arrives.
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(aResponse().withStatus(200)
                .withFixedDelay(15_000)
                .withHeader("Content-Type", "application/json")
                .withBody("{}")));
        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
            // Out of time is this side's verdict, not a refusal by opik-inference: a retry may well help.
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrail checks are unavailable, retry later");
        }
    }

    @Test
    @DisplayName("a threshold in the config is rejected")
    void validate__whenThresholdInConfig__thenBadRequest() {
        var request = request(descriptor(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"],\"threshold\":0.5}"));

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .contains("validations[0].config.threshold");
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    static Stream<Arguments> invalidRequests() {
        return Stream.of(
                Arguments.of("blank text", GuardrailsValidationRequest.builder()
                        .text("  ")
                        .validations(List.of(descriptor(GuardrailType.PROMPT_INJECTION, "{}")))
                        .build(), "text must not be blank"),
                Arguments.of("a null check", GuardrailsValidationRequest.builder()
                        .text("some text")
                        .validations(Arrays.asList(descriptor(GuardrailType.PROMPT_INJECTION, "{}"), null))
                        .build(), "validations[1].<list element> must not be null"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRequests")
    @DisplayName("invalid requests are rejected before any check")
    void validate__whenRequestIsInvalid__thenUnprocessable(String scenario, GuardrailsValidationRequest request,
            String expectedError) {
        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
            assertThat(response.readEntity(com.comet.opik.api.error.ErrorMessage.class).errors())
                    .containsExactly(expectedError);
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("a workspace whose organization is not enabled gets 403 before any check runs")
    void validate__whenOrganizationNotEnabled__thenForbidden() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, randomUUID().toString(), USER);
        mockWorkspaceFeatures(apiKey, workspaceName, false);
        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrails is available on the Enterprise plan");
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("running checks needs the guardrail policy view permission")
    void validate__whenGuardrailPolicyViewDenied__thenForbidden() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                WorkspaceUserPermission.GUARDRAIL_POLICY_VIEW.getValue());

        try (var response = guardrailsResourceClient.validate(request(descriptor(GuardrailType.PROMPT_INJECTION, "{}")),
                apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("logging check results needs the guardrail policy view permission")
    void guardrailsBatch__whenGuardrailPolicyViewDenied__thenForbidden() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                WorkspaceUserPermission.GUARDRAIL_POLICY_VIEW.getValue());
        var guardrails = new GuardrailsGenerator().generateGuardrailsForTrace(idGenerator.generateId(),
                idGenerator.generateId(), randomUUID().toString());

        try (var response = guardrailsResourceClient.sendAddBatch(guardrails, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    @Test
    @DisplayName("a member with view but not update runs checks and logs their results")
    void validateAndBatch__whenOnlyGuardrailPolicyUpdateDenied__thenAllowed() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, randomUUID().toString(), USER);
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                WorkspaceUserPermission.GUARDRAIL_POLICY_UPDATE.getValue());
        mockWorkspaceFeatures(apiKey, workspaceName, true);
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(
                "{\"request_id\":\"req_3\",\"cache_hit\":false,\"latency_ms\":10,"
                        + "\"result\":{\"answers\":{\"0.injection\":{\"type\":\"noul\",\"noul\":0.01}}}}")));

        try (var response = guardrailsResourceClient.validate(request(descriptor(GuardrailType.PROMPT_INJECTION, "{}")),
                apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
        }

        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .id(null)
                .projectName(randomUUID().toString())
                .usage(null)
                .feedbackScores(null)
                .build();
        var traceId = traceResourceClient.createTrace(trace, apiKey, workspaceName);
        guardrailsResourceClient.addBatch(new GuardrailsGenerator().generateGuardrailsForTrace(traceId,
                idGenerator.generateId(), trace.projectName()), apiKey, workspaceName);
    }

    @Test
    @DisplayName("a platform that can't tell whether the organization is enabled gets 503, not the plan message")
    void validate__whenPlatformCannotTell__thenServiceUnavailable() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, randomUUID().toString(), USER);
        wireMock.server().stubFor(post(urlPathEqualTo(FEATURES_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .willReturn(aResponse().withStatus(500)));
        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        try (var response = guardrailsResourceClient.validate(request, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo("Could not verify that 'guardrails' is enabled for this workspace, retry later");
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("the platform is asked about the feature only by this endpoint, once per cache period")
    void validate__featureLookupIsOnDemandAndCached() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, randomUUID().toString(), USER);
        mockWorkspaceFeatures(apiKey, workspaceName, true);
        wireMock.server().stubFor(post(urlPathEqualTo(DECIDE_PATH)).willReturn(okJson(
                "{\"request_id\":\"req_2\",\"cache_hit\":false,\"latency_ms\":10,"
                        + "\"result\":{\"answers\":{\"0.injection\":{\"type\":\"noul\",\"noul\":0.01}}}}")));

        try (var toggles = client.target(baseURI + "/v1/private/toggles").request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(toggles.getStatus()).isEqualTo(HttpStatus.SC_OK);
        }
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(FEATURES_PATH)));

        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        for (int call = 0; call < 2; call++) {
            try (var response = guardrailsResourceClient.validate(request, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            }
        }

        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo(FEATURES_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey)));
        wireMock.server().verify(2, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    @Test
    @DisplayName("a workspace whose organization is not enabled logs traces and guardrail results as before, without asking the platform")
    void guardrailsBatch__whenOrganizationNotEnabled__thenLoggedAsBefore() {
        var apiKey = randomUUID().toString();
        var workspaceName = randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, randomUUID().toString(), USER);
        mockWorkspaceFeatures(apiKey, workspaceName, false);
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .id(null)
                .projectName(randomUUID().toString())
                .usage(null)
                .feedbackScores(null)
                .build();
        var traceId = traceResourceClient.createTrace(trace, apiKey, workspaceName);
        var guardrails = new GuardrailsGenerator().generateGuardrailsForTrace(traceId, idGenerator.generateId(),
                trace.projectName());

        guardrailsResourceClient.addBatch(guardrails, apiKey, workspaceName);

        var actual = traceResourceClient.getById(traceId, workspaceName, apiKey);
        assertThat(actual.guardrailsValidations()).hasSize(1);
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(FEATURES_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey)));
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(DECIDE_PATH)));
    }

    private void mockWorkspaceFeatures(String apiKey, String workspaceName, boolean guardrails) {
        wireMock.server().stubFor(post(urlPathEqualTo(FEATURES_PATH))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .withRequestBody(matchingJsonPath("$.features[0]", equalTo("guardrails")))
                .willReturn(okJson("{\"workspaceName\":\"%s\",\"features\":{\"guardrails\":%s}}"
                        .formatted(workspaceName, guardrails))));
    }

    private static GuardrailsValidationRequest request(ValidationDescriptor... descriptors) {
        return GuardrailsValidationRequest.builder().text(TEXT).validations(List.of(descriptors)).build();
    }

    private static ValidationDescriptor descriptor(GuardrailType type, String config) {
        return ValidationDescriptor.builder().type(type).config(JsonUtils.getJsonNodeFromString(config)).build();
    }

    private static ValidationDescriptor modelDescriptor(UUID modelId) {
        return descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId));
    }

    private UUID model(GuardrailTrainingRunStatus status) {
        return model(status, idGenerator.generateId());
    }

    /** A guardrail model of the test workspace with one run in the status, written directly: a check only reads it. */
    private UUID model(GuardrailTrainingRunStatus status, UUID runId) {
        var modelId = idGenerator.generateId();
        template.inTransaction(WRITE, handle -> {
            handle.createUpdate("""
                    INSERT INTO guardrail_models(id, workspace_id, name, config, created_by, last_updated_by)
                    VALUES (:id, :workspaceId, :name, :config, :user, :user)
                    """)
                    .bind("id", modelId.toString())
                    .bind("workspaceId", WORKSPACE_ID)
                    .bind("name", "model-" + modelId)
                    .bind("config", "{\"version\":1,\"prompt\":\"Does the text promise a refund?\"}")
                    .bind("user", USER)
                    .execute();
            handle.createUpdate("""
                    INSERT INTO guardrail_training_runs(id, model_id, workspace_id, status, attempt, metadata,
                        created_by, last_updated_by)
                    VALUES (:id, :modelId, :workspaceId, :status, 1, '{}', :user, :user)
                    """)
                    .bind("id", runId.toString())
                    .bind("modelId", modelId.toString())
                    .bind("workspaceId", WORKSPACE_ID)
                    .bind("status", status.name())
                    .bind("user", USER)
                    .execute();
            return null;
        });
        return modelId;
    }
}
