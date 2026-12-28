package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetItemStreamRequest;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.ExperimentStatus;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.Project;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.TestSuiteMetadataKeys;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.LlmProviderApiKeyResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.DatasetItemDAO;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.llm.gemini.GeminiModelName;
import com.comet.opik.infrastructure.llm.openai.OpenaiModelName;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.util.context.Context;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ExperimentsResourceExecuteTest {

    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(32);
    private static final String CUSTOM_PROVIDER_NAME = "gateway";
    private static final String CUSTOM_MODEL = "custom-llm/" + CUSTOM_PROVIDER_NAME + "/mistral-large-2411";

    private static final String CHAT_COMPLETION = """
            {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"gpt-5",
             "choices":[{"index":0,"message":{"role":"assistant","content":"4"},"finish_reason":"stop"}]}
            """;

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER);

    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE, ZOOKEEPER).join();
        wireMock = WireMockUtils.startWireMock();
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICKHOUSE, DATABASE_NAME);
        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);
        app = newTestDropwizardAppExtension(
                AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(List.of(new CustomConfig("datasetVersioningMigration.lazyEnabled", "true")))
                        .build());
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private ExperimentResourceClient experimentResourceClient;
    private TraceResourceClient traceResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private LlmProviderApiKeyResourceClient llmProviderApiKeyResourceClient;
    private DatasetItemDAO legacyItems;

    @BeforeAll
    void beforeAll(ClientSupport client, Injector injector) {
        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        experimentResourceClient = new ExperimentResourceClient(client, baseURI, podamFactory);
        traceResourceClient = new TraceResourceClient(client, baseURI);
        datasetResourceClient = new DatasetResourceClient(client, baseURI);
        llmProviderApiKeyResourceClient = new LlmProviderApiKeyResourceClient(client);
        legacyItems = injector.getInstance(DatasetItemDAO.class);
    }

    @Test
    void executeSendsTheSavedReasoningEffortForAnOpenAiModel() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, ProviderApiKey.builder()
                .provider(LlmProvider.OPEN_AI)
                .apiKey("sk-test")
                .baseUrl(wireMock.runtimeInfo().getHttpBaseUrl() + upstreamPath)
                .build());

        execute(workspace, OpenaiModelName.GPT_5.toString(), "low");

        assertThat(awaitUpstreamRequestBodies(upstreamPath))
                .hasSize(1)
                .allSatisfy(body -> assertThat(body.path("reasoning_effort").asText()).isEqualTo("low"));
    }

    @Test
    void executeSendsNoReasoningEffortForANonOpenAiModel() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));

        execute(workspace, CUSTOM_MODEL, "low");

        assertThat(awaitUpstreamRequestBodies(upstreamPath))
                .hasSize(1)
                .allSatisfy(body -> assertThat(body.has("reasoning_effort")).isFalse());
    }

    @Test
    void executeRecordsAnItemOverTheRenderBudgetAsATraceWithTheReason() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));
        var maxRenderedChars = TestConfigUtils.loadConfigTest().getTemplates().maxRenderedChars();
        var dataset = createDatasetWithOneItem(workspace,
                RandomStringUtils.secure().nextAlphanumeric(maxRenderedChars + 1));

        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .prompts(List.of(promptVariant(CUSTOM_MODEL)))
                .build(), workspace.apiKey(), workspace.name());
        var experimentId = response.experiments().getFirst().experimentId();

        var experiment = await().atMost(Duration.ofSeconds(60))
                .until(() -> experimentResourceClient.getExperiment(experimentId, workspace.apiKey(),
                        workspace.name()), found -> found.status() != null && found.status().isTerminal());
        assertThat(experiment.status()).isEqualTo(ExperimentStatus.COMPLETED);
        var items = experimentResourceClient.getExperimentItems(experiment.name(), workspace.apiKey(),
                workspace.name());
        assertThat(items).hasSize(1);
        var trace = traceResourceClient.getById(items.getFirst().traceId(), workspace.name(), workspace.apiKey());
        var expectedMessage = "Rendered template exceeds max characters '%d'".formatted(maxRenderedChars);
        assertThat(trace.errorInfo()).isEqualTo(ErrorInfo.builder()
                .exceptionType("IllegalArgumentException")
                .message(expectedMessage)
                .traceback(expectedMessage)
                .build());
        assertThat(wireMock.server().findAll(postRequestedFor(urlPathEqualTo(upstreamPath + "/chat/completions"))))
                .isEmpty();
    }

    @Test
    void executeWithSeveralPromptsCreatesTheMissingProjectOnceForAllOfThem() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));
        var dataset = createDatasetWithOneItem(workspace);
        var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(12);
        var prompts = IntStream.range(0, 5)
                .mapToObj(i -> promptVariant(CUSTOM_MODEL).toBuilder().experimentName("variant-" + i).build())
                .toList();

        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .projectName(projectName)
                .prompts(prompts)
                .build(), workspace.apiKey(), workspace.name());

        assertThat(response.experiments()).hasSize(prompts.size());
        var experiments = experimentResourceClient.findExperiments(1, 10, dataset.id(), null, null, null, false,
                null, null, null, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK).content();
        assertThat(experiments).hasSize(prompts.size());
        assertThat(experiments).extracting(Experiment::projectName).containsOnly(projectName);
        assertThat(experiments.stream().map(Experiment::projectId).distinct().toList())
                .singleElement()
                .isNotNull();
    }

    @Test
    void executePinsAnExperimentCreatedWithOnlyAHistoricalVersionHash() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));
        var dataset = createDatasetWithOneItem(workspace);
        var historical = datasetResourceClient.listVersions(dataset.id(), workspace.apiKey(), workspace.name())
                .content().getFirst();
        datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                .datasetId(dataset.id())
                .batchGroupId(UUID.randomUUID())
                .items(List.of(DatasetItem.builder().source(DatasetItemSource.MANUAL)
                        .data(Map.of("question", TextNode.valueOf("Newer case")))
                        .build()))
                .build(), workspace.name(), workspace.apiKey());
        var latest = datasetResourceClient.listVersions(dataset.id(), workspace.apiKey(), workspace.name())
                .content().getFirst();
        assertThat(latest.id()).isNotEqualTo(historical.id());
        assertThat(latest.isLatest()).isTrue();
        assertThat(latest.itemsTotal()).isEqualTo(2);

        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .versionHash(historical.versionHash())
                .prompts(List.of(promptVariant(CUSTOM_MODEL)))
                .build(), workspace.apiKey(), workspace.name());

        var experimentId = response.experiments().getFirst().experimentId();
        assertThat(experimentResourceClient.getExperiment(experimentId, workspace.apiKey(), workspace.name())
                .datasetVersionId()).isEqualTo(historical.id());
        assertThat(response.totalItems()).isEqualTo(1);
    }

    @Test
    void executeRejectsAnotherDatasetsVersionIdEvenWhenTheVersionHashMatches() {
        var workspace = newWorkspace();
        createProviderApiKey(workspace, customProviderApiKey(stubUpstream()));
        var dataset = createLegacyTestSuite(workspace, "What is 2 + 2?");
        var other = createLegacyTestSuite(workspace, "What is 5 + 5?");
        for (var suite : List.of(dataset, other)) {
            var streamRequest = DatasetItemStreamRequest.builder().datasetName(suite.name()).build();
            assertThat(datasetResourceClient.streamDatasetItems(streamRequest, workspace.apiKey(), workspace.name()))
                    .hasSize(1);
        }
        var version = datasetResourceClient.listVersions(dataset.id(), workspace.apiKey(), workspace.name())
                .content().getFirst();
        var foreignVersion = datasetResourceClient.listVersions(other.id(), workspace.apiKey(), workspace.name())
                .content().getFirst();
        assertThat(foreignVersion.id()).isNotEqualTo(version.id());
        assertThat(foreignVersion.versionHash()).isEqualTo(version.versionHash());

        var request = ExperimentExecutionRequest.builder()
                .datasetId(dataset.id())
                .datasetName(dataset.name())
                .datasetVersionId(foreignVersion.id())
                .prompts(List.of(promptVariant(CUSTOM_MODEL)))
                .build();

        try (var response = experimentResourceClient.callExecute(request, workspace.apiKey(), workspace.name())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        assertThat(experimentResourceClient.findExperiments(1, 10, false, workspace.apiKey(), workspace.name())
                .content()).isEmpty();
    }

    @Test
    void firstExecutionPinsTheMigratedVersionAndRecordsItsTraceProvenance() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));
        var question = "What is 2 + 2?";
        var suite = createLegacyTestSuite(workspace, question);
        assertThat(datasetResourceClient.listVersions(suite.id(), workspace.apiKey(), workspace.name()).content())
                .isEmpty();

        var experimentName = RandomStringUtils.secure().nextAlphanumeric(20);
        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetId(suite.id())
                .datasetName(suite.name())
                .prompts(List.of(promptVariant(CUSTOM_MODEL).toBuilder().experimentName(experimentName).build()))
                .build(), workspace.apiKey(), workspace.name());

        assertThat(response.totalItems()).isEqualTo(1);
        var migrated = datasetResourceClient.listVersions(suite.id(), workspace.apiKey(), workspace.name())
                .content().getFirst();
        var experimentId = response.experiments().getFirst().experimentId();
        assertThat(experimentResourceClient.getExperiment(experimentId, workspace.apiKey(), workspace.name())
                .datasetVersionId()).isEqualTo(migrated.id());
        assertThat(awaitUpstreamRequestBodies(upstreamPath)).singleElement()
                .satisfies(body -> assertThat(body.path("messages").path(0).path("content").asText())
                        .isEqualTo(question));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            var items = experimentResourceClient.getExperimentItems(experimentName, workspace.apiKey(),
                    workspace.name());
            assertThat(items).singleElement().satisfies(item -> {
                var trace = traceResourceClient.getById(item.traceId(), workspace.name(), workspace.apiKey());
                assertThat(trace.metadata().path(TestSuiteMetadataKeys.DATASET_VERSION_HASH).asText())
                        .isEqualTo(migrated.versionHash());
            });
        });
    }

    @ParameterizedTest
    @EnumSource(DatasetType.class)
    void executeRejectsAnEmptyDatasetOrTestSuiteWithoutCreatingExperiments(DatasetType type) {
        var workspace = newWorkspace();
        var dataset = DatasetResourceClient.buildDataset(podamFactory).toBuilder().type(type).build();
        var datasetId = datasetResourceClient.createDataset(dataset, workspace.apiKey(), workspace.name());

        var request = ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(datasetId)
                .prompts(List.of(ExperimentExecutionRequest.PromptVariant.builder()
                        .model(CUSTOM_MODEL)
                        .messages(List.of(ExperimentExecutionRequest.PromptVariant.Message.builder()
                                .role("user")
                                .content(TextNode.valueOf("{{question}}"))
                                .build()))
                        .build()))
                .build();

        try (var response = experimentResourceClient.callExecute(request, workspace.apiKey(), workspace.name())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo(
                            "Dataset '%s' has no items in the selected version. Add items to it before running an experiment"
                                    .formatted(dataset.name()));
        }

        var experiments = experimentResourceClient.findExperiments(1, 10, datasetId, null, null, null, false, null,
                null, null, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK);
        assertThat(experiments.content()).isEmpty();
    }

    @Test
    void executeRejectsAGeminiPromptWithAnUnsupportedCustomParameterWithoutCreatingExperiments() {
        var workspace = newWorkspace();
        createProviderApiKey(workspace, ProviderApiKey.builder()
                .provider(LlmProvider.GEMINI)
                .apiKey("gemini-key")
                .build());
        var dataset = createDatasetWithOneItem(workspace);

        var request = ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .prompts(List.of(promptVariant(GeminiModelName.GEMINI_2_5_FLASH.toString()).toBuilder()
                        .configs(Map.of("custom_parameters", JsonUtils.getJsonNodeFromString("""
                                {"top_k": 40}""")))
                        .build()))
                .build();

        try (var response = experimentResourceClient.callExecute(request, workspace.apiKey(), workspace.name())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            assertThat(response.readEntity(ErrorMessage.class).getMessage()).startsWith(
                    "Unsupported Gemini setting in custom_parameters, key 'top_k', supported '[temperature, ");
        }

        var experiments = experimentResourceClient.findExperiments(1, 10, dataset.id(), null, null, null, false,
                null, null, null, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK);
        assertThat(experiments.content()).isEmpty();
    }

    @Test
    void executeAcceptsAProjectNameOfMaxLength() {
        var workspace = newWorkspace();
        var upstreamPath = stubUpstream();
        createProviderApiKey(workspace, customProviderApiKey(upstreamPath));
        var dataset = createDatasetWithOneItem(workspace);
        var projectName = RandomStringUtils.secure().nextAlphanumeric(Project.NAME_MAX_LENGTH);

        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .projectName(projectName)
                .prompts(List.of(promptVariant(CUSTOM_MODEL)))
                .build(), workspace.apiKey(), workspace.name());

        assertThat(response.experiments()).hasSize(1);
        var experiments = experimentResourceClient.findExperiments(1, 10, dataset.id(), null, null, null, false,
                null, null, null, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK).content();
        assertThat(experiments).extracting(Experiment::projectName).containsExactly(projectName);
    }

    @Test
    void executeRejectsATooLongProjectName() {
        var workspace = newWorkspace();
        var dataset = createDatasetWithOneItem(workspace);
        var request = ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .projectName(RandomStringUtils.secure().nextAlphanumeric(Project.NAME_MAX_LENGTH + 1))
                .prompts(List.of(promptVariant(CUSTOM_MODEL)))
                .build();

        try (var response = experimentResourceClient.callExecute(request, workspace.apiKey(), workspace.name())) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
            var expectedError = new ValidationErrors(List.of("projectName cannot exceed 150 characters"));
            assertThat(response.readEntity(ValidationErrors.class)).isEqualTo(expectedError);
        }

        var experiments = experimentResourceClient.findExperiments(1, 10, dataset.id(), null, null, null, false,
                null, null, null, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK);
        assertThat(experiments.content()).isEmpty();
    }

    private record ValidationErrors(List<String> errors) {
    }

    private record Workspace(String apiKey, String name, String id) {
    }

    private Workspace newWorkspace() {
        var workspace = new Workspace(
                "apiKey-" + UUID.randomUUID(),
                "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32),
                UUID.randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(),
                workspace.id(), USER);
        return workspace;
    }

    private String stubUpstream() {
        var upstreamPath = "/upstream-" + RandomStringUtils.secure().nextAlphanumeric(12);
        wireMock.server().stubFor(post(urlPathEqualTo(upstreamPath + "/chat/completions"))
                .willReturn(okJson(CHAT_COMPLETION)));
        return upstreamPath;
    }

    private void createProviderApiKey(Workspace workspace, ProviderApiKey providerApiKey) {
        llmProviderApiKeyResourceClient.createProviderApiKey(providerApiKey, workspace.apiKey(), workspace.name(),
                HttpStatus.SC_CREATED);
    }

    private ProviderApiKey customProviderApiKey(String upstreamPath) {
        return ProviderApiKey.builder()
                .provider(LlmProvider.CUSTOM_LLM)
                .providerName(CUSTOM_PROVIDER_NAME)
                .apiKey("gateway-key")
                .baseUrl(wireMock.runtimeInfo().getHttpBaseUrl() + upstreamPath)
                .configuration(Map.of("provider_name", CUSTOM_PROVIDER_NAME, "models", CUSTOM_MODEL))
                .build();
    }

    private record CreatedDataset(String name, UUID id) {
    }

    /** Seeds the legacy row through its write path because the versioned upload endpoint creates a version. */
    private CreatedDataset createLegacyTestSuite(Workspace workspace, String question) {
        var dataset = DatasetResourceClient.buildDataset(podamFactory).toBuilder().type(DatasetType.TEST_SUITE).build();
        var datasetId = datasetResourceClient.createDataset(dataset, workspace.apiKey(), workspace.name());
        var item = DatasetItem.builder()
                .id(TestIdGeneratorFactory.create().generateId())
                .source(DatasetItemSource.MANUAL)
                .data(Map.of("question", TextNode.valueOf(question)))
                .build();
        assertThat(legacyItems.save(datasetId, List.of(item))
                .contextWrite(Context.of(RequestContext.WORKSPACE_ID, workspace.id(), RequestContext.USER_NAME, USER))
                .block()).isEqualTo(1L);
        return new CreatedDataset(dataset.name(), datasetId);
    }

    private CreatedDataset createDatasetWithOneItem(Workspace workspace) {
        return createDatasetWithOneItem(workspace, "What is 2 + 2?");
    }

    private CreatedDataset createDatasetWithOneItem(Workspace workspace, String question) {
        var dataset = DatasetResourceClient.buildDataset(podamFactory);
        var datasetId = datasetResourceClient.createDataset(dataset, workspace.apiKey(), workspace.name());
        datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                .datasetId(datasetId)
                .items(List.of(DatasetItem.builder()
                        .source(DatasetItemSource.MANUAL)
                        .data(Map.of("question", TextNode.valueOf(question)))
                        .build()))
                .build(), workspace.name(), workspace.apiKey());
        return new CreatedDataset(dataset.name(), datasetId);
    }

    private static ExperimentExecutionRequest.PromptVariant promptVariant(String model) {
        return ExperimentExecutionRequest.PromptVariant.builder()
                .model(model)
                .messages(List.of(ExperimentExecutionRequest.PromptVariant.Message.builder()
                        .role("user")
                        .content(TextNode.valueOf("{{question}}"))
                        .build()))
                .build();
    }

    private void execute(Workspace workspace, String model, String reasoningEffort) {
        var dataset = createDatasetWithOneItem(workspace);

        var response = experimentResourceClient.execute(ExperimentExecutionRequest.builder()
                .datasetName(dataset.name())
                .datasetId(dataset.id())
                .prompts(List.of(promptVariant(model).toBuilder()
                        .configs(Map.of("reasoningEffort", TextNode.valueOf(reasoningEffort)))
                        .build()))
                .build(), workspace.apiKey(), workspace.name());

        assertThat(response.totalItems()).isEqualTo(1);
    }

    private List<JsonNode> awaitUpstreamRequestBodies(String upstreamPath) {
        var pattern = postRequestedFor(urlPathEqualTo(upstreamPath + "/chat/completions"));
        await().atMost(Duration.ofSeconds(30))
                .until(() -> !wireMock.server().findAll(pattern).isEmpty());
        return wireMock.server().findAll(pattern).stream()
                .map(LoggedRequest::getBodyAsString)
                .map(JsonUtils::getJsonNodeFromString)
                .toList();
    }
}
