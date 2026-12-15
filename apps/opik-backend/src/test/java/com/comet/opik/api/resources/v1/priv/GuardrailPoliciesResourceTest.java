package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.GuardrailExecutionScope;
import com.comet.opik.api.GuardrailPolicy;
import com.comet.opik.api.GuardrailPolicy.GuardrailPolicyPage;
import com.comet.opik.api.GuardrailPolicyRule;
import com.comet.opik.api.GuardrailTrainingRunStatus;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.apache.http.HttpStatus;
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
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Guardrail Policies Resource Test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class GuardrailPoliciesResourceTest {

    private static final String RESOURCE_PATH = "%s/v1/private/guardrails/policies";
    private static final String USER = randomUUID().toString();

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
                        // Required with the toggle on; the policy endpoints never call opik-inference.
                        new TestDropwizardAppExtensionUtils.CustomConfig("inference.url",
                                wireMock.runtimeInfo().getHttpBaseUrl()),
                        new TestDropwizardAppExtensionUtils.CustomConfig("inference.credential",
                                randomUUID().toString())))
                .build());
    }

    private ClientSupport client;
    private String baseURI;
    private TransactionTemplate template;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate template) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        this.template = template;
        ClientSupportUtils.config(client);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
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

    private static GuardrailPolicyRule rule(GuardrailType type, String config) {
        return GuardrailPolicyRule.builder().type(type).config(JsonUtils.getJsonNodeFromString(config)).build();
    }

    private static GuardrailPolicy policy(String name, GuardrailPolicyRule... rules) {
        return GuardrailPolicy.builder().name(name).rules(List.of(rules)).build();
    }

    private static GuardrailPolicy piiPolicy(String name) {
        return policy(name, rule(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"]}"));
    }

    private static GuardrailPolicyRule modelRule(UUID modelId) {
        return rule(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId));
    }

    /**
     * A guardrail model of the workspace with one run in the status, written directly: the models API is not this
     * test's, and a rule only reads the rows.
     */
    private UUID model(Workspace workspace, GuardrailTrainingRunStatus status) {
        var modelId = TestIdGeneratorFactory.create().generateId();
        var runId = TestIdGeneratorFactory.create().generateId();
        template.inTransaction(WRITE, handle -> {
            handle.createUpdate("""
                    INSERT INTO guardrail_models(id, workspace_id, name, config, created_by, last_updated_by)
                    VALUES (:id, :workspaceId, :name, :config, :user, :user)
                    """)
                    .bind("id", modelId.toString())
                    .bind("workspaceId", workspace.id())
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
                    .bind("workspaceId", workspace.id())
                    .bind("status", status.name())
                    .bind("user", USER)
                    .execute();
            return null;
        });
        return modelId;
    }

    private void assertRejected(Workspace workspace, GuardrailPolicy policy, String message) {
        try (var response = request(workspace, "").post(Entity.json(policy))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage()).isEqualTo(message);
        }
    }

    private Invocation.Builder request(Workspace workspace, String path) {
        return client.target(RESOURCE_PATH.formatted(baseURI) + path)
                .request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
    }

    private GuardrailPolicy create(Workspace workspace, GuardrailPolicy policy) {
        UUID id;
        try (var response = request(workspace, "").post(Entity.json(policy))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
            assertThat(response.hasEntity()).isFalse();
            id = TestUtils.getIdFromLocation(response.getLocation());
        }
        return get(workspace, id);
    }

    private GuardrailPolicy get(Workspace workspace, UUID id) {
        try (var response = request(workspace, "/" + id).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailPolicy.class);
        }
    }

    private int getStatus(Workspace workspace, UUID id) {
        try (var response = request(workspace, "/" + id).get()) {
            return response.getStatus();
        }
    }

    private GuardrailPolicyPage find(Workspace workspace, String name, List<SortingField> sorting, int page,
            int size) {
        var target = client.target(RESOURCE_PATH.formatted(baseURI))
                .queryParam("page", page)
                .queryParam("size", size);
        if (name != null) {
            target = target.queryParam("name", name);
        }
        if (sorting != null) {
            target = target.queryParam("sorting", TestUtils.toURLEncodedQueryParam(sorting));
        }
        try (var response = target.request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(GuardrailPolicyPage.class);
        }
    }

    private Response find(Workspace workspace, String names, GuardrailExecutionScope executionScope) {
        var target = client.target(RESOURCE_PATH.formatted(baseURI));
        if (names != null) {
            target = target.queryParam("names", names);
        }
        if (executionScope != null) {
            target = target.queryParam("execution_scope", executionScope.getValue());
        }
        return target.request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .get();
    }

    @Test
    @DisplayName("create stores only the user's settings, and get returns the policy")
    void createAndGet() {
        var workspace = newWorkspace();
        var request = GuardrailPolicy.builder()
                .name("support-bot")
                .description("Checks for the support agent")
                .rules(List.of(
                        rule(GuardrailType.TOPIC,
                                "{\"allowed_topics\":[\" billing \",\"shipping\"],\"restricted_topics\":[]}"),
                        rule(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"],\"language\":\"en\"}"),
                        rule(GuardrailType.PROMPT_INJECTION, "{}")))
                .build();

        var created = create(workspace, request);

        assertThat(created.name()).isEqualTo("support-bot");
        assertThat(created.description()).isEqualTo("Checks for the support agent");
        assertThat(created.executionScope()).isEqualTo(GuardrailExecutionScope.ON_REQUEST);
        assertThat(created.createdBy()).isEqualTo(USER);
        assertThat(created.lastUpdatedBy()).isEqualTo(USER);
        assertThat(created.createdAt()).isNotNull();
        assertThat(created.rules()).containsExactly(
                rule(GuardrailType.TOPIC, "{\"allowed_topics\":[\"billing\",\"shipping\"]}"),
                rule(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"]}"),
                rule(GuardrailType.PROMPT_INJECTION, "{}"));
    }

    @Test
    @DisplayName("create keeps an id the client sends, and rejects one that is not a UUID v7")
    void createWithClientId() {
        var workspace = newWorkspace();
        var id = TestIdGeneratorFactory.create().generateId();

        assertThat(create(workspace, piiPolicy("client-id").toBuilder().id(id).build()).id()).isEqualTo(id);
        try (var response = request(workspace, "").post(Entity.json(
                piiPolicy("random-id").toBuilder().id(randomUUID()).build()))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
        }
    }

    Stream<Arguments> writes() {
        var id = "/" + randomUUID();
        return Stream.of(
                Arguments.of("create", "", (Function<Invocation.Builder, Response>) builder -> builder
                        .post(Entity.json(piiPolicy("support-bot")))),
                Arguments.of("update", id, (Function<Invocation.Builder, Response>) builder -> builder
                        .put(Entity.json(piiPolicy("support-bot")))),
                Arguments.of("delete", id, (Function<Invocation.Builder, Response>) Invocation.Builder::delete));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("writes")
    @DisplayName("writing a policy needs the guardrail policy update permission")
    void writeWithoutGuardrailPolicyUpdatePermissionIsForbidden(String endpoint, String path,
            Function<Invocation.Builder, Response> call) {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_UPDATE.getValue());

        try (var response = call.apply(request(workspace, path))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    Stream<Arguments> reads() {
        return Stream.of(
                Arguments.of("get", "/" + randomUUID()),
                Arguments.of("find", ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("reads")
    @DisplayName("reading policies needs the guardrail policy view permission")
    void readWithoutGuardrailPolicyViewPermissionIsForbidden(String endpoint, String path) {
        var workspace = new Workspace(randomUUID().toString(), randomUUID().toString(), randomUUID().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_VIEW.getValue());

        try (var response = request(workspace, path).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    @Test
    @DisplayName("a member with view but not update reads policies")
    void readWithoutGuardrailPolicyUpdatePermissionIsAllowed() {
        var workspace = newWorkspace();
        var created = create(workspace, piiPolicy("support-bot"));
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.GUARDRAIL_POLICY_UPDATE.getValue());

        for (var path : List.of("/" + created.id(), "")) {
            try (var response = request(workspace, path).get()) {
                assertThat(response.getStatus()).as(path).isEqualTo(HttpStatus.SC_OK);
            }
        }
    }

    @Test
    @DisplayName("writing a policy does not need the workspace settings permission")
    void writeWithoutWorkspaceSettingsPermissionIsAllowed() {
        // A Write member: denied workspace settings, granted everything else.
        var workspace = newWorkspace();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), workspace.apiKey(), workspace.name(),
                WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE.getValue());

        var created = create(workspace, piiPolicy("support-bot"));
        try (var response = request(workspace, "/" + created.id()).put(Entity.json(piiPolicy("renamed")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        try (var response = request(workspace, "/" + created.id()).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    @Test
    @DisplayName("policy names are unique in a workspace, ignoring case, and only there")
    void nameIsUniquePerWorkspace() {
        var workspace = newWorkspace();
        create(workspace, piiPolicy("Support-Bot"));

        try (var response = request(workspace, "").post(Entity.json(piiPolicy("support-bot")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
        }
        create(newWorkspace(), piiPolicy("support-bot"));
    }

    @Test
    @DisplayName("a custom classifier rule carries a prompt, or a model of the workspace with a completed run")
    void customClassifierRules() {
        var workspace = newWorkspace();
        var modelId = model(workspace, GuardrailTrainingRunStatus.COMPLETED);

        var withPrompt = create(workspace, policy("with-prompt", rule(GuardrailType.CUSTOM_CLASSIFIER,
                "{\"prompt\":\"  Does the text promise a refund?  \"}")));
        var withModel = create(workspace, policy("with-model", modelRule(modelId),
                rule(GuardrailType.PROMPT_INJECTION, "{}")));

        // The prompt is trimmed; the model id is kept as the one setting of its rule.
        assertThat(withPrompt.rules()).containsExactly(
                rule(GuardrailType.CUSTOM_CLASSIFIER, "{\"prompt\":\"Does the text promise a refund?\"}"));
        assertThat(withModel.rules()).containsExactlyInAnyOrder(rule(GuardrailType.PROMPT_INJECTION, "{}"),
                modelRule(modelId));

        // An update swaps one shape for the other.
        try (var response = request(workspace, "/" + withPrompt.id()).put(Entity.json(policy("with-prompt",
                modelRule(modelId))))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
        assertThat(get(workspace, withPrompt.id()).rules()).containsExactly(modelRule(modelId));
    }

    @Test
    @DisplayName("a rule names only a model of the workspace that has a completed training run")
    void modelRuleNeedsAUsableModelOfTheWorkspace() {
        var workspace = newWorkspace();
        var queued = model(workspace, GuardrailTrainingRunStatus.QUEUED);
        var failed = model(workspace, GuardrailTrainingRunStatus.FAILED);
        var another = model(newWorkspace(), GuardrailTrainingRunStatus.COMPLETED);
        var noRun = "Guardrail model has no completed training run yet, field 'rules[0].config.model_id'";
        var noModel = "Guardrail model not found in the workspace, field 'rules[0].config.model_id'";

        assertRejected(workspace, policy("policy", modelRule(queued)), noRun);
        assertRejected(workspace, policy("policy", modelRule(failed)), noRun);
        assertRejected(workspace, policy("policy", modelRule(another)), noModel);
        assertRejected(workspace, policy("policy", modelRule(randomUUID())), noModel);
        assertThat(find(workspace, null, null, 1, 10).total()).isZero();

        // On update as on create, and a refused update leaves the policy as it was.
        var created = create(workspace, piiPolicy("policy"));
        try (var response = request(workspace, "/" + created.id())
                .put(Entity.json(policy("policy", modelRule(queued))))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage()).isEqualTo(noRun);
        }
        assertThat(get(workspace, created.id())).isEqualTo(created);
    }

    static Stream<Arguments> invalidRules() {
        var tooManyTopics = IntStream.rangeClosed(1, 255).mapToObj(i -> "\"topic " + i + "\"").toList();
        return Stream.of(
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER, "{}")),
                        "rules[0].config needs prompt or model_id"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER,
                        "{\"prompt\":\"Is this spam?\",\"model_id\":\"" + randomUUID() + "\"}")),
                        "rules[0].config needs prompt or model_id, not both"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER, "{\"prompt\":\" \"}")),
                        "rules[0].config.prompt must be a non-blank string"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER,
                        "{\"prompt\":\"" + "p".repeat(10_001) + "\"}")),
                        "rules[0].config.prompt cannot exceed 10,000 characters"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"the-model\"}")),
                        "rules[0].config.model_id must be a UUID"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER,
                        "{\"prompt\":\"Is this spam?\",\"threshold\":0.5}")),
                        "rules[0].config.threshold is not accepted: thresholds are set by the server"),
                Arguments.of(List.of(rule(GuardrailType.CUSTOM_CLASSIFIER,
                        "{\"prompt\":\"Is this spam?\",\"language\":\"en\"}")),
                        "Custom classifier config has unsupported keys, config 'rules[0].config', keys 'language'"),
                Arguments.of(List.of(rule(GuardrailType.PII, "{\"entities\":[\"PERSON\"]}"),
                        rule(GuardrailType.PII, "{\"entities\":[\"URL\"]}")),
                        "rules[1].type 'PII' is repeated: a policy holds at most one rule per type"),
                Arguments.of(List.of(rule(GuardrailType.LLM_JUDGE, "{}")),
                        "rules[0].type 'LLM_JUDGE' is not supported"),
                Arguments.of(List.of(rule(GuardrailType.PII, "[\"PERSON\"]")),
                        "rules[0].config must be an object"),
                Arguments.of(List.of(rule(GuardrailType.PROMPT_INJECTION, "{\"threshold\":0.5}")),
                        "rules[0].config.threshold is not accepted: thresholds are set by the server"),
                Arguments.of(List.of(rule(GuardrailType.PII, "{\"entities\":[]}")),
                        "rules[0].config.entities must be a list of 1 to 13 strings"),
                Arguments.of(List.of(rule(GuardrailType.PII, "{\"entities\":[\"PERSON\",\" \"]}")),
                        "rules[0].config.entities must contain only non-blank strings"),
                Arguments.of(List.of(rule(GuardrailType.PII, "{\"entities\":[\"PERSON\",\"PERSON \"]}")),
                        "rules[0].config.entities contains a value more than once"),
                Arguments.of(List.of(rule(GuardrailType.PII, "{\"entities\":[\"US_SSN\"]}")),
                        "rules[0].config.entities contains the unsupported class 'US_SSN'"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC, "{\"restricted_topics\":[\"None of these\"]}")),
                        "rules[0].config.restricted_topics cannot contain 'none of these'"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC, "{\"allowed_topics\":[]}")),
                        "rules[0].config needs allowed_topics or restricted_topics"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC,
                        "{\"allowed_topics\":[\"Billing\"],\"restricted_topics\":[\"politics\",\"billing\"]}")),
                        "rules[0].config has 'Billing' in both allowed_topics and restricted_topics"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC,
                        "{\"allowed_topics\":[\"Işık\"],\"restricted_topics\":[\"IŞIK\"]}")),
                        "rules[0].config has 'Işık' in both allowed_topics and restricted_topics"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC,
                        "{\"restricted_topics\":[\"" + "a".repeat(257) + "\"]}")),
                        "rules[0].config.restricted_topics has a topic longer than 256 characters"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC, "{\"allowed_topics\":" + tooManyTopics + "}")),
                        "rules[0].config.allowed_topics must be a list of 1 to 254 strings"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC, "{\"allowed_topics\":[\"Billing\",\"billing\"]}")),
                        "rules[0].config.allowed_topics contains 'billing' more than once, ignoring case"),
                Arguments.of(List.of(rule(GuardrailType.TOPIC, "{\"restricted_topics\":[\"Işık\",\"IŞIK\"]}")),
                        "rules[0].config.restricted_topics contains 'IŞIK' more than once, ignoring case"));
    }

    @ParameterizedTest
    @MethodSource("invalidRules")
    @DisplayName("invalid rules are rejected with the reason")
    void invalidRulesAreRejected(List<GuardrailPolicyRule> rules, String message) {
        var workspace = newWorkspace();
        var request = GuardrailPolicy.builder().name("policy").rules(rules).build();

        try (var response = request(workspace, "").post(Entity.json(request))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage()).isEqualTo(message);
        }
        assertThat(find(workspace, null, null, 1, 10).total()).isZero();
    }

    @Test
    @DisplayName("a workspace whose organization does not have guardrails gets 403 on every endpoint")
    void organizationWithoutGuardrailsIsForbidden() {
        var workspace = newWorkspace(false);

        try (var response = request(workspace, "").post(Entity.json(piiPolicy("policy")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrails is available on the Enterprise plan");
        }
        try (var response = request(workspace, "").get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
        try (var response = request(workspace, "/" + randomUUID()).get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
        try (var response = request(workspace, "/" + randomUUID()).put(Entity.json(piiPolicy("policy")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
        try (var response = request(workspace, "/" + randomUUID()).delete()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
    }

    @Test
    @DisplayName("a browser session is checked with its own session cookie")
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
    @DisplayName("a policy without rules is rejected")
    void policyWithoutRulesIsRejected() {
        try (var response = request(newWorkspace(), "").post(Entity.json(policy("policy")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
        }
    }

    @Test
    @DisplayName("update replaces the policy and its rules")
    void update() {
        var workspace = newWorkspace();
        var created = create(workspace, policy("policy",
                rule(GuardrailType.PII, "{\"entities\":[\"PERSON\"]}"),
                rule(GuardrailType.PROMPT_INJECTION, "{}")));
        var replacement = GuardrailPolicy.builder()
                .name("renamed")
                .executionScope(GuardrailExecutionScope.GLOBAL)
                .rules(List.of(rule(GuardrailType.TOPIC,
                        "{\"allowed_topics\":[\"billing\"],\"restricted_topics\":[\"politics\"]}")))
                .build();

        try (var response = request(workspace, "/" + created.id()).put(Entity.json(replacement))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        var updated = get(workspace, created.id());
        assertThat(updated.name()).isEqualTo("renamed");
        assertThat(updated.description()).isNull();
        assertThat(updated.executionScope()).isEqualTo(GuardrailExecutionScope.GLOBAL);
        assertThat(updated.rules()).containsExactly(
                rule(GuardrailType.TOPIC, "{\"allowed_topics\":[\"billing\"],\"restricted_topics\":[\"politics\"]}"));
        assertThat(updated.createdAt()).isEqualTo(created.createdAt());
        assertThat(updated.lastUpdatedAt()).isAfter(created.lastUpdatedAt());
    }

    @Test
    @DisplayName("update answers 404 for another workspace's policy and 409 for a taken name")
    void updateErrors() {
        var workspace = newWorkspace();
        var first = create(workspace, piiPolicy("first"));
        create(workspace, piiPolicy("second"));

        try (var response = request(workspace, "/" + first.id()).put(Entity.json(piiPolicy("SECOND")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
        }
        try (var response = request(newWorkspace(), "/" + first.id()).put(Entity.json(piiPolicy("other")))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        assertThat(get(workspace, first.id())).isEqualTo(first);
    }

    @Test
    @DisplayName("find pages a workspace's policies, newest first unless sorted, and filters by name")
    void find() {
        var workspace = newWorkspace();
        var supportBot = create(workspace, piiPolicy("support-bot"));
        var salesBot = create(workspace, piiPolicy("sales-bot"));
        var internal = create(workspace, piiPolicy("internal"));
        create(newWorkspace(), piiPolicy("other-bot"));

        var newestFirst = find(workspace, null, null, 1, 10);
        assertThat(newestFirst.total()).isEqualTo(3);
        assertThat(newestFirst.content()).containsExactly(internal, salesBot, supportBot);
        assertThat(newestFirst.sortableBy()).containsExactly("name", "created_at", "last_updated_at");

        var byNameDescending = find(workspace, null,
                List.of(SortingField.builder().field("name").direction(Direction.DESC).build()), 1, 10);
        assertThat(byNameDescending.content()).containsExactly(supportBot, salesBot, internal);

        var secondBot = find(workspace, "BOT", null, 2, 1);
        assertThat(secondBot.total()).isEqualTo(2);
        assertThat(secondBot.page()).isEqualTo(2);
        assertThat(secondBot.content()).containsExactly(supportBot);

        // LIKE wildcards in the name filter match only themselves.
        Stream.of("_", "%", "support_bot").forEach(name -> assertThat(find(workspace, name, null, 1, 10).total())
                .as(name).isZero());
    }

    @Test
    @DisplayName("delete removes the workspace's policy and leaves other workspaces alone")
    void delete() {
        var workspace = newWorkspace();
        var otherWorkspace = newWorkspace();
        var deleted = create(workspace, piiPolicy("deleted"));
        var kept = create(workspace, piiPolicy("kept"));
        var otherWorkspacePolicy = create(otherWorkspace, piiPolicy("deleted"));

        Stream.of(deleted.id(), otherWorkspacePolicy.id(), randomUUID()).forEach(id -> {
            try (var response = request(workspace, "/" + id).delete()) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }
        });

        assertThat(getStatus(workspace, deleted.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, kept.id())).isEqualTo(HttpStatus.SC_OK);
        assertThat(get(otherWorkspace, otherWorkspacePolicy.id())).isEqualTo(otherWorkspacePolicy);
        assertThat(getStatus(workspace, otherWorkspacePolicy.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        // The deleted policy's name is free again.
        create(workspace, piiPolicy("deleted"));
    }

    static Stream<Arguments> filterCases() {
        return Stream.of(
                Arguments.of("a name in another case", "[\"SUPPORT-BOT\"]", null, List.of("support-bot")),
                Arguments.of("a name stored with a trailing space", "[\"padded-bot\"]", null,
                        List.of("padded-bot ")),
                Arguments.of("several names", "[\"support-bot\",\"padded-bot\"]", null,
                        List.of("support-bot", "padded-bot ")),
                Arguments.of("a name that does not exist", "[\"missing\"]", null, List.of()),
                Arguments.of("the global scope", null, GuardrailExecutionScope.GLOBAL,
                        List.of("workspace-wide", "all-requests")),
                Arguments.of("the on request scope", null, GuardrailExecutionScope.ON_REQUEST,
                        List.of("support-bot", "padded-bot ", "sales-bot")),
                Arguments.of("names and a scope together", "[\"support-bot\",\"workspace-wide\"]",
                        GuardrailExecutionScope.GLOBAL, List.of("workspace-wide")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("filterCases")
    @DisplayName("find filters by exact names and by execution scope")
    void findByNamesAndExecutionScope(String scenario, String names, GuardrailExecutionScope executionScope,
            List<String> expectedNames) {
        var workspace = newWorkspace();
        var created = Stream.of(
                piiPolicy("support-bot"),
                piiPolicy("padded-bot "),
                piiPolicy("sales-bot"),
                policy("workspace-wide", rule(GuardrailType.TOPIC, "{\"restricted_topics\":[\"politics\"]}"))
                        .toBuilder().executionScope(GuardrailExecutionScope.GLOBAL).build(),
                piiPolicy("all-requests").toBuilder().executionScope(GuardrailExecutionScope.GLOBAL).build())
                .map(policy -> create(workspace, policy))
                .collect(Collectors.toMap(GuardrailPolicy::name, Function.identity()));
        create(newWorkspace(), piiPolicy("other-global").toBuilder()
                .executionScope(GuardrailExecutionScope.GLOBAL).build());

        try (var response = find(workspace, names, executionScope)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            assertThat(response.readEntity(GuardrailPolicyPage.class).content())
                    .containsExactlyInAnyOrderElementsOf(expectedNames.stream().map(created::get).toList());
        }
    }

    @Test
    @DisplayName("find rejects names that are not a JSON array")
    void findWithInvalidNames() {
        try (var response = find(newWorkspace(), "support-bot", null)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Invalid query param names 'support-bot'");
        }
    }

    @Test
    @DisplayName("Deleting policies by id removes the workspace's, with their rules, and leaves the rest alone")
    void deleteBatch() {
        var workspace = newWorkspace();
        var otherWorkspace = newWorkspace();
        var first = create(workspace, piiPolicy("first"));
        var second = create(workspace, piiPolicy("second"));
        var kept = create(workspace, piiPolicy("kept"));
        var elsewhere = create(otherWorkspace, piiPolicy("first"));

        try (var response = request(workspace, "/delete")
                .post(Entity.json(new BatchDelete(Set.of(first.id(), second.id(), elsewhere.id(), randomUUID()))))) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        assertThat(getStatus(workspace, first.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, second.id())).isEqualTo(HttpStatus.SC_NOT_FOUND);
        assertThat(getStatus(workspace, kept.id())).isEqualTo(HttpStatus.SC_OK);
        assertThat(get(otherWorkspace, elsewhere.id())).isEqualTo(elsewhere);
        // Their names are free again: the rules went with them.
        create(workspace, piiPolicy("first"));
        create(workspace, piiPolicy("second"));
    }
}
