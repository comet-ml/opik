package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Column;
import com.comet.opik.api.CreateDatasetItemsFromSpansRequest;
import com.comet.opik.api.CreateDatasetItemsFromTracesRequest;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemBatchUpdate;
import com.comet.opik.api.DatasetItemChanges;
import com.comet.opik.api.DatasetItemEdit;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetItemStreamRequest;
import com.comet.opik.api.DatasetItemUpdate;
import com.comet.opik.api.DatasetItemsDelete;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.DatasetVersionDiff;
import com.comet.opik.api.DatasetVersionSummary;
import com.comet.opik.api.DatasetVersionTag;
import com.comet.opik.api.DatasetVersionUpdate;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.EvaluatorType;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.filter.DatasetItemField;
import com.comet.opik.api.filter.DatasetItemFilter;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.DatasetVersionDAO;
import com.comet.opik.domain.DatasetVersionDiffStats;
import com.comet.opik.domain.DatasetVersionService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.SpanEnrichmentOptions;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.TraceEnrichmentOptions;
import com.comet.opik.domain.experiments.aggregations.ExperimentAggregatesService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import io.r2dbc.spi.Statement;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.hc.core5.http.HttpStatus;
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
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItem;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItems;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItemsContain;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItemsInAnyOrder;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItemsInOrder;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_EDIT;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_VIEW;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Dataset Version Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class DatasetVersionResourceTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE = UUID.randomUUID().toString();
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICKHOUSE, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(List.of(
                                new CustomConfig("serviceToggles.datasetVersioningEnabled", "true")))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private ClientSupport client;
    private DatasetResourceClient datasetResourceClient;
    private ExperimentResourceClient experimentResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private TransactionTemplate mySqlTemplate;
    private ExperimentAggregatesService experimentAggregatesService;
    private TransactionTemplateAsync clickHouseTemplate;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate mySqlTemplate, Injector injector) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        this.mySqlTemplate = mySqlTemplate;

        ClientSupportUtils.config(client);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);

        datasetResourceClient = new DatasetResourceClient(client, baseURI);
        experimentResourceClient = new ExperimentResourceClient(client, baseURI, factory);
        traceResourceClient = new TraceResourceClient(client, baseURI);
        spanResourceClient = new SpanResourceClient(client, baseURI);
        experimentAggregatesService = injector.getInstance(ExperimentAggregatesService.class);
        clickHouseTemplate = injector.getInstance(TransactionTemplateAsync.class);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    private UUID createDataset(String name) {
        var dataset = buildDataset().toBuilder()
                .id(null)
                .name(name)
                .build();

        return datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(factory);
    }

    private void createDatasetItems(UUID datasetId, int count) {
        List<DatasetItem> itemsList = IntStream.range(0, count)
                .mapToObj(i -> {
                    DatasetItem item = DatasetResourceClient.buildDatasetItem(factory);
                    Map<String, JsonNode> data = Map.of(
                            "input", JsonUtils.getJsonNodeFromString("\"test input " + i + "\""),
                            "output", JsonUtils.getJsonNodeFromString("\"test output " + i + "\""));
                    return item.toBuilder()
                            .id(null)
                            .source(DatasetItemSource.MANUAL) // Explicitly set source
                            .traceId(null) // MANUAL source must have null traceId
                            .spanId(null) // MANUAL source must have null spanId
                            .data(data)
                            .build();
                })
                .toList();

        var batch = DatasetItemBatch.builder()
                .datasetId(datasetId)
                .items(itemsList)
                .batchGroupId(UUID.randomUUID()) // Unique batch_group_id to create new version
                .build();

        datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);
    }

    private List<DatasetItem> generateDatasetItems(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> {
                    Map<String, JsonNode> data = Map.of(
                            "input", JsonUtils.getJsonNodeFromString("\"test input " + UUID.randomUUID() + "\""),
                            "output", JsonUtils.getJsonNodeFromString("\"test output " + UUID.randomUUID() + "\""));
                    return DatasetItem.builder()
                            .source(DatasetItemSource.SDK) // Required field
                            .data(data)
                            .build();
                })
                .toList();
    }

    /**
     * Creates dataset items WITHOUT batch_group_id (simulates old SDK behavior).
     * This will mutate the latest version instead of creating a new one.
     */
    private void createDatasetItemsWithoutBatchGroupId(UUID datasetId, int count) {
        List<DatasetItem> itemsList = IntStream.range(0, count)
                .mapToObj(i -> {
                    DatasetItem item = DatasetResourceClient.buildDatasetItem(factory);
                    Map<String, JsonNode> data = Map.of(
                            "input", JsonUtils.getJsonNodeFromString("\"test input " + i + "\""),
                            "output", JsonUtils.getJsonNodeFromString("\"test output " + i + "\""));
                    return item.toBuilder()
                            .id(null)
                            .source(DatasetItemSource.MANUAL)
                            .traceId(null)
                            .spanId(null)
                            .data(data)
                            .build();
                })
                .toList();

        var batch = DatasetItemBatch.builder()
                .datasetId(datasetId)
                .items(itemsList)
                // NO batch_group_id - simulates old SDK
                .build();

        datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);
    }

    /**
     * Gets the latest version for a dataset.
     */
    private DatasetVersion getLatestVersion(UUID datasetId) {
        var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
        assertThat(versions.content()).isNotEmpty();
        return versions.content().getFirst();
    }

    private void deleteDatasetItem(UUID itemId) {
        // Create a delete request with a unique batchGroupId to create a new version
        var deleteRequest = DatasetItemsDelete.builder()
                .itemIds(Set.of(itemId))
                .batchGroupId(UUID.randomUUID())
                .build();
        datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);
    }

    @Nested
    @DisplayName("List Dataset Versions:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ListVersions {

        @Test
        @DisplayName("Success: List versions with pagination")
        void listVersions__whenMultipleVersions__thenReturnPaginated() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            final int VERSION_COUNT = 3;

            // Create multiple versions (each createDatasetItems call creates a version with toggle ON)
            for (int i = 1; i <= VERSION_COUNT; i++) {
                createDatasetItems(datasetId, 1);
            }

            // When - Get first page with size 2
            var page = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE, 1, 2);

            // Then
            assertThat(page.page()).isEqualTo(1);
            assertThat(page.size()).isEqualTo(2);
            assertThat(page.total()).isEqualTo(VERSION_COUNT);
            assertThat(page.content()).hasSize(2);

            // Verify versions are sorted by created_at DESC (newest first)
            // With auto-created versions, the latest should be first
            assertThat(page.content().getFirst().isLatest()).isTrue();

            // When - Get second page
            var page2 = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE, 2, 2);

            // Then
            assertThat(page2.content()).hasSize(1);
        }

        @Test
        @DisplayName("Success: List versions for empty dataset")
        void listVersions__whenNoVersions__thenReturnEmptyPage() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When
            var page = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);

            // Then
            assertThat(page.content()).isEmpty();
            assertThat(page.total()).isEqualTo(0);
        }
    }

    @Nested
    @DisplayName("Retrieve Version by Name:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RetrieveVersion {

        @Test
        @DisplayName("Success: Retrieve version by name")
        void retrieveVersion__whenValidVersionName__thenReturnVersion() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            final int VERSION_COUNT = 3;

            // Create multiple versions
            for (int i = 1; i <= VERSION_COUNT; i++) {
                createDatasetItems(datasetId, 1);
            }

            // When - Retrieve v1 (first version)
            var version = datasetResourceClient.retrieveVersion(datasetId, "v1", API_KEY, TEST_WORKSPACE);

            // Then
            assertThat(version).isNotNull();
            assertThat(version.versionName()).isEqualTo("v1");
            assertThat(version.datasetId()).isEqualTo(datasetId);
        }

        @Test
        @DisplayName("Success: Retrieve latest version by name")
        void retrieveVersion__whenLatestVersionName__thenReturnLatestVersion() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            final int VERSION_COUNT = 3;

            // Create multiple versions
            for (int i = 1; i <= VERSION_COUNT; i++) {
                createDatasetItems(datasetId, 1);
            }

            // When - Retrieve v3 (should be latest)
            var version = datasetResourceClient.retrieveVersion(datasetId, "v3", API_KEY, TEST_WORKSPACE);

            // Then
            assertThat(version).isNotNull();
            assertThat(version.versionName()).isEqualTo("v3");
            assertThat(version.isLatest()).isTrue();
        }

        static Stream<Arguments> invalidVersionScenarios() {
            return Stream.of(
                    Arguments.of("v999", HttpStatus.SC_NOT_FOUND, "non-existent version"),
                    Arguments.of("invalid", HttpStatus.SC_UNPROCESSABLE_ENTITY, "invalid format"),
                    Arguments.of("v", HttpStatus.SC_UNPROCESSABLE_ENTITY, "missing version number"),
                    Arguments.of("1", HttpStatus.SC_UNPROCESSABLE_ENTITY, "missing 'v' prefix"));
        }

        @ParameterizedTest(name = "Error: {2}")
        @MethodSource("invalidVersionScenarios")
        void retrieveVersion__whenInvalidInput__thenReturnExpectedError(
                String versionName, int expectedStatus, String scenario) {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            // When
            try (var response = datasetResourceClient.callRetrieveVersion(datasetId, versionName, API_KEY,
                    TEST_WORKSPACE)) {
                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
            }
        }
    }

    @Nested
    @DisplayName("Compare Versions:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CompareVersions {

        @Test
        @DisplayName("Success: latest compared with draft reports every item unchanged")
        void compareVersions__whenLatestWithDraft__thenReturnAllItemsUnchanged() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            var itemCount = RandomUtils.secure().randomInt(1, 7);
            createDatasetItems(datasetId, itemCount);

            var actualDiff = datasetResourceClient.compareVersions(datasetId, null, null, API_KEY, TEST_WORKSPACE);

            var expectedDiff = DatasetVersionDiff.builder()
                    .fromVersion(DatasetVersionService.LATEST_TAG)
                    .toVersion("draft")
                    .statistics(DatasetVersionDiffStats.builder()
                            .itemsUnchanged(itemCount)
                            .build())
                    .build();
            assertThat(actualDiff).isEqualTo(expectedDiff);
        }
    }

    @Nested
    @DisplayName("Get Version by Hash:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetVersionByHash {

        @Test
        @DisplayName("Success: Get an older version by its hash")
        void getVersionByHash__whenOlderVersionHash__thenReturnThatVersion() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            for (int i = 1; i <= 3; i++) {
                createDatasetItems(datasetId, 1);
            }
            var expected = datasetResourceClient.retrieveVersion(datasetId, "v2", API_KEY, TEST_WORKSPACE);

            var version = datasetResourceClient.getVersionByHash(datasetId, expected.versionHash(), API_KEY,
                    TEST_WORKSPACE);

            assertThat(version).usingRecursiveComparison().isEqualTo(expected);
            assertThat(version.isLatest()).isFalse();
        }

        @Test
        @DisplayName("Error: Unknown hash returns not found")
        void getVersionByHash__whenUnknownHash__thenReturnNotFound() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            try (var response = datasetResourceClient.callGetVersionByHash(datasetId, "deadbeef", API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Error: Returns forbidden when DATASET_VIEW permission is denied")
        void getVersionByHash__whenDatasetViewDenied__thenReturnForbidden() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.DATASET_VIEW.getValue());

            try (var response = datasetResourceClient.callGetVersionByHash(UUID.randomUUID(), "deadbeef", apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Error: Hash from another dataset returns not found")
        void getVersionByHash__whenHashBelongsToAnotherDataset__thenReturnNotFound() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var otherDatasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(otherDatasetId, 1);
            var otherHash = getLatestVersion(otherDatasetId).versionHash();

            try (var response = datasetResourceClient.callGetVersionByHash(datasetId, otherHash, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }
    }

    @Nested
    @DisplayName("Required permissions")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RequiredPermissions {

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var base = "/v1/private/datasets/" + UUID.randomUUID() + "/versions";
            var versionHash = RandomStringUtils.secure().nextAlphanumeric(8);
            var tag = RandomStringUtils.secure().nextAlphanumeric(10);
            return Stream.of(
                    ProtectedEndpoint.patch(base + "/hash/" + versionHash, DATASET_EDIT),
                    ProtectedEndpoint.post(base + "/hash/" + versionHash + "/tags", DATASET_EDIT),
                    ProtectedEndpoint.delete(base + "/" + versionHash + "/tags/" + tag, DATASET_EDIT),
                    ProtectedEndpoint.post(base + "/restore", DATASET_EDIT),
                    ProtectedEndpoint.get(base, DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/hash/" + versionHash, DATASET_VIEW),
                    ProtectedEndpoint.post(base + "/retrieve", DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/diff", DATASET_VIEW));
        }

        @ParameterizedTest
        @MethodSource("protectedEndpoints")
        @DisplayName("Dataset version endpoints pass exactly their required permissions to auth endpoint")
        void annotatedEndpointPassesExactlyItsRequiredPermissionsToAuthEndpoint(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest
        @MethodSource("permissionDenials")
        @DisplayName("Dataset version endpoints return 403 when a required permission is denied")
        void annotatedEndpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }
    }

    @Nested
    @DisplayName("Tag Management:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TagManagement {

        @Test
        @DisplayName("Success: Create tag for existing version")
        void createTag__whenValidVersion__thenReturnNoContent() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // When - Add tag to version
            var tag = DatasetVersionTag.builder()
                    .tag("production")
                    .build();

            datasetResourceClient.createVersionTag(datasetId, versionHash, tag, API_KEY, TEST_WORKSPACE);

            // Then - Verify tag was added (along with automatic 'latest' tag)
            var page = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(page.content().getFirst().tags()).contains("production", DatasetVersionService.LATEST_TAG);
        }

        @Test
        @DisplayName("Error: Create duplicate tag")
        void createTag__whenDuplicateTag__thenReturnConflict() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // Add a tag first
            var tag = DatasetVersionTag.builder()
                    .tag("v1.0")
                    .build();
            datasetResourceClient.createVersionTag(datasetId, versionHash, tag, API_KEY, TEST_WORKSPACE);

            // When - Try to add same tag again
            try (var response = datasetResourceClient.callCreateVersionTag(datasetId, versionHash, tag, API_KEY,
                    TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                var error = response.readEntity(ErrorMessage.class);
                assertThat(error.errors())
                        .contains(DatasetVersionService.ERROR_TAG_EXISTS.formatted("v1.0"));
            }
        }

        @Test
        @DisplayName("Error: Create tag for non-existent version")
        void createTag__whenVersionNotFound__thenReturnNotFound() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            var nonExistentHash = "nonexistenthash";

            var tag = DatasetVersionTag.builder()
                    .tag("production")
                    .build();

            // When
            try (var response = datasetResourceClient.callCreateVersionTag(datasetId, nonExistentHash, tag, API_KEY,
                    TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Success: Delete tag")
        void deleteTag__whenValidTag__thenReturnNoContent() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // First add a tag to delete
            var tag = DatasetVersionTag.builder()
                    .tag("staging")
                    .build();
            datasetResourceClient.createVersionTag(datasetId, versionHash, tag, API_KEY, TEST_WORKSPACE);

            // When - Delete tag
            datasetResourceClient.deleteVersionTag(datasetId, versionHash, "staging", API_KEY, TEST_WORKSPACE);

            // Then - Verify tag was removed
            var page = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(page.content().getFirst().tags()).doesNotContain("staging");
        }

        @Test
        @DisplayName("Success: Delete non-existent tag is idempotent")
        void deleteTag__whenTagNotFound__thenReturnNoContent() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // When - Try to delete a non-existent tag (should be idempotent)
            datasetResourceClient.deleteVersionTag(datasetId, versionHash, "nonexistent", API_KEY, TEST_WORKSPACE);

            // Then - Should succeed without error (idempotent operation)
        }

        @Test
        @DisplayName("Error: Cannot delete 'latest' tag")
        void deleteTag__whenLatestTag__thenReturnBadRequest() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();
            assertThat(version.tags()).contains(DatasetVersionService.LATEST_TAG);

            // When - Try to delete 'latest' tag
            try (var response = datasetResourceClient.callDeleteVersionTag(datasetId, versionHash,
                    DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                var error = response.readEntity(ErrorMessage.class);
                assertThat(error.errors()).contains(
                        DatasetVersionService.ERROR_CANNOT_DELETE_LATEST_TAG
                                .formatted(DatasetVersionService.LATEST_TAG));
            }

            // Verify 'latest' tag still exists on the version by listing versions
            var page = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(page.content()).hasSize(1);

            var versionFromList = page.content().getFirst();
            assertThat(versionFromList.versionHash()).isEqualTo(versionHash);
            assertThat(versionFromList.tags()).contains(DatasetVersionService.LATEST_TAG);
        }
    }

    @Nested
    @DisplayName("Update Dataset Version:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateVersion {

        @Test
        @DisplayName("Success: Update change_description and add tags")
        void updateVersion__whenUpdateDescriptionAndAddTags__thenVersionUpdated() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // When
            var updateRequest = DatasetVersionUpdate.builder()
                    .changeDescription("Updated description")
                    .tagsToAdd(List.of("new-tag"))
                    .build();

            var updatedVersion = datasetResourceClient.updateVersion(datasetId, versionHash, updateRequest, API_KEY,
                    TEST_WORKSPACE);

            // Then
            assertThat(updatedVersion.versionHash()).isEqualTo(versionHash);
            assertThat(updatedVersion.isLatest()).isTrue();
            assertThat(updatedVersion.changeDescription()).isEqualTo("Updated description");
            assertThat(updatedVersion.tags()).containsAll(List.of("new-tag", DatasetVersionService.LATEST_TAG));
        }

        @Test
        @DisplayName("Error: Update version with duplicate tag")
        void updateVersion__whenDuplicateTag__thenReturnConflict() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // Add a tag first
            var addTagRequest = DatasetVersionUpdate.builder()
                    .tagsToAdd(List.of("existing-tag"))
                    .build();
            datasetResourceClient.updateVersion(datasetId, versionHash, addTagRequest, API_KEY, TEST_WORKSPACE);

            // When - Try to add a tag that already exists
            var updateRequest = DatasetVersionUpdate.builder()
                    .tagsToAdd(List.of("existing-tag"))
                    .build();

            try (var response = datasetResourceClient.callUpdateVersion(datasetId, versionHash, updateRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                var error = response.readEntity(ErrorMessage.class);
                assertThat(error.errors()).contains("One or more tags already exist for this dataset");
            }
        }

        @Test
        @DisplayName("Success: Update version with duplicate tags in payload are deduplicated")
        void updateVersion__whenDuplicateTagsInPayload__thenDeduplicatedAndAdded() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);
            String versionHash = version.versionHash();

            // When - Update with duplicate tags in the request
            var updateRequest = DatasetVersionUpdate.builder()
                    .tagsToAdd(List.of("new-tag", "another-tag", "new-tag", "another-tag"))
                    .build();

            var updatedVersion = datasetResourceClient.updateVersion(datasetId, versionHash, updateRequest, API_KEY,
                    TEST_WORKSPACE);

            // Then - Verify tags were deduplicated
            assertThat(updatedVersion.tags())
                    .containsExactlyInAnyOrder("new-tag", "another-tag", DatasetVersionService.LATEST_TAG);
        }

        @Test
        @DisplayName("Error: Update non-existent version")
        void updateVersion__whenVersionNotFound__thenReturnNotFound() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            var nonExistentHash = "nonexistent";

            var updateRequest = DatasetVersionUpdate.builder()
                    .changeDescription("Updated")
                    .build();

            // When
            try (var response = datasetResourceClient.callUpdateVersion(datasetId, nonExistentHash, updateRequest,
                    API_KEY, TEST_WORKSPACE)) {
                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }
    }

    @Nested
    @DisplayName("Version Snapshot Tests:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class VersionSnapshotTests {

        @Test
        @DisplayName("Success: Create version and verify snapshot")
        void putItems__whenItemsExist__thenCreateVersion() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When - Create items (this creates a version automatically with toggle ON)
            createDatasetItems(datasetId, 3);
            var version = getLatestVersion(datasetId);

            // Then - Verify version was created with correct statistics
            assertThat(version.itemsTotal()).isEqualTo(3);
            assertThat(version.itemsAdded()).isEqualTo(3); // First version, all items are new
            assertThat(version.itemsModified()).isEqualTo(0);
            assertThat(version.itemsDeleted()).isEqualTo(0);

            // Verify snapshot items can be fetched by version
            var versionedItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version.versionHash(), API_KEY, TEST_WORKSPACE);

            assertThat(versionedItems.content()).hasSize(3);
            assertThat(versionedItems.total()).isEqualTo(3);
        }

        @Test
        @DisplayName("Success: Fetch items by version hash and tag")
        void getItems__whenVersionSpecified__thenReturnVersionedItems() {
            // Given - Create dataset with items (creates a version automatically)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version = getLatestVersion(datasetId);

            // Add a custom tag for testing
            var tag = DatasetVersionTag.builder().tag("baseline").build();
            datasetResourceClient.createVersionTag(datasetId, version.versionHash(), tag, API_KEY, TEST_WORKSPACE);

            // When - Fetch by version hash
            var itemsByHash = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version.versionHash(), API_KEY, TEST_WORKSPACE);

            // Then - Verify items returned
            assertThat(itemsByHash.content()).hasSize(2);

            // When - Fetch by version tag
            var itemsByTag = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "baseline", API_KEY, TEST_WORKSPACE);

            // Then - Verify items returned
            assertThat(itemsByTag.content()).hasSize(2);

            // When - Fetch by 'latest' tag
            var itemsByLatest = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE);

            // Then - Verify items returned
            assertThat(itemsByLatest.content()).hasSize(2);
        }

        @Test
        @DisplayName("Success: Multiple PUT calls create multiple versions")
        void putItems__whenMultipleCalls__thenCreateMultipleVersions() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When - Create items multiple times (each creates a version)
            createDatasetItems(datasetId, 3);
            var version1 = getLatestVersion(datasetId);

            createDatasetItems(datasetId, 2);
            var version2 = getLatestVersion(datasetId);

            // Then - Verify two versions were created
            assertThat(version2.id()).isNotEqualTo(version1.id());

            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            // Version 2 has more items (built on top of version 1)
            assertThat(version2.itemsTotal()).isEqualTo(5); // 3 + 2
        }

        @Test
        @DisplayName("Success: Version name is auto-incremented and formatted as 'v1', 'v2', etc.")
        void putItems__whenMultipleVersions__thenVersionNameAutoIncremented() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When - Create multiple versions
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);

            createDatasetItems(datasetId, 1);
            var version2 = getLatestVersion(datasetId);

            createDatasetItems(datasetId, 1);
            var version3 = getLatestVersion(datasetId);

            // Then - Verify version names are correctly formatted
            assertThat(version1.versionName()).isEqualTo("v1");
            assertThat(version2.versionName()).isEqualTo("v2");
            assertThat(version3.versionName()).isEqualTo("v3");

            // Verify all versions in list have correct names
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(3);

            // Versions are ordered by creation time DESC (v3, v2, v1)
            assertThat(versions.content().get(0).versionName()).isEqualTo("v3");
            assertThat(versions.content().get(1).versionName()).isEqualTo("v2");
            assertThat(versions.content().get(2).versionName()).isEqualTo("v1");
        }

        @Test
        @DisplayName("Success: UUID-based hash allows same content in different versions")
        void putItems__whenSameContent__thenGenerateUniqueHash() {
            // Given - Create two datasets with identical items
            var dataset1Id = createDataset(UUID.randomUUID().toString());
            var dataset2Id = createDataset(UUID.randomUUID().toString());

            // Create identical items for both datasets
            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .data(Map.of("key", JsonUtils.getJsonNodeFromString("\"value\"")))
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetId(dataset1Id)
                            .items(List.of(item))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    TEST_WORKSPACE,
                    API_KEY);

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetId(dataset2Id)
                            .items(List.of(item))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // When - Get versions for both datasets
            var version1 = getLatestVersion(dataset1Id);
            var version2 = getLatestVersion(dataset2Id);

            // Then - Verify both have different hashes (UUID-based, not content-based)
            assertThat(version1.versionHash()).isNotEqualTo(version2.versionHash());
        }

        @Test
        @DisplayName("Error: Fetch items with non-existent version")
        void getItems__whenVersionNotFound__thenReturnNotFound() {
            // Given
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            // When - Try to fetch with non-existent version
            try (var response = datasetResourceClient.callGetDatasetItems(
                    datasetId, 1, 10, "nonexistent", API_KEY, TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Success: Same item in multiple versions should have stable IDs")
        void putItems__whenSameItemInMultipleVersions__thenStableIdsAcrossVersions() {
            // Given - Create dataset with items (creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = generateDatasetItems(2);

            var batch = DatasetItemBatch.builder()
                    .items(items)
                    .datasetId(datasetId)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Add tag to first version
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items from version 1
            var v1ItemsPage = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE);
            var v1Items = v1ItemsPage.content();
            var v1ItemIds = v1Items.stream().map(DatasetItem::id).toList();

            // When - Add more items (creates version 2 on top of version 1)
            createDatasetItems(datasetId, 1);

            // Add tag to version 2
            var version2 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version2.versionHash(),
                    DatasetVersionTag.builder().tag("v2").build(), API_KEY, TEST_WORKSPACE);

            // Get items from version 2
            var v2ItemsPage = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE);
            var v2Items = v2ItemsPage.content();
            var v2ItemIds = v2Items.stream().map(DatasetItem::id).toList();

            // Then - Verify that:
            // 1. Each version has the expected number of items
            assertThat(v1Items).hasSize(2);
            assertThat(v2Items).hasSize(3); // 2 original + 1 new

            // 2. Items carried over from v1 to v2 have stable IDs (not regenerated per version)
            assertThat(v2ItemIds).containsAll(v1ItemIds)
                    .as("Version 2 should contain all item IDs from version 1 (stable across versions)");
        }
    }

    @Nested
    @DisplayName("Restore Dataset Version:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RestoreVersion {

        @Test
        @DisplayName("Success: Restore to previous version creates new version")
        void restoreVersion__whenNotLatest__thenCreateNewVersion() {
            // Given - Create dataset with 3 items (creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            var originalItems = generateDatasetItems(3);

            var batch1 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(originalItems)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch1, TEST_WORKSPACE, API_KEY);

            // Tag version 1
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get v1 items to identify item to delete via applyDeltaChanges
            var v1Items = datasetResourceClient.getDatasetItems(datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE)
                    .content();
            var itemToDelete = v1Items.getFirst();

            // Create version 2 by applying delta (deleting one item)
            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .deletedIds(Set.of(itemToDelete.id()))
                    .tags(List.of("v2"))
                    .build();
            var version2 = datasetResourceClient.applyDatasetItemChanges(datasetId, changes, false, API_KEY,
                    TEST_WORKSPACE);
            assertThat(version2.itemsTotal()).isEqualTo(2);

            // When - Restore to v1
            var restoredVersion = datasetResourceClient.restoreVersion(datasetId, "v1", API_KEY, TEST_WORKSPACE);

            // Then - Should have created a new version with 3 items
            assertThat(restoredVersion.id()).isNotEqualTo(version1.id()).isNotEqualTo(version2.id());
            assertThat(restoredVersion.itemsTotal()).isEqualTo(3);
            assertThat(restoredVersion.changeDescription()).contains("Restored from version: v1");

            // Verify the items in the latest version
            var latestItems = datasetResourceClient.getDatasetItems(datasetId, 1, 10,
                    DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE);
            assertThat(latestItems.content()).hasSize(3);
        }

        @Test
        @DisplayName("Success: Restore to latest version returns it as-is (no-op)")
        void restoreVersion__whenLatest__thenNoOp() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            // Tag as v1
            var version = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // When - Restore to v1 (which is already latest)
            var restoredVersion = datasetResourceClient.restoreVersion(datasetId, "v1", API_KEY, TEST_WORKSPACE);

            // Then - Should return the same version (no-op)
            assertThat(restoredVersion.id()).isEqualTo(version.id());
            assertThat(restoredVersion.itemsTotal()).isEqualTo(2);
        }

        @Test
        @DisplayName("Success: Restore version by hash instead of tag")
        void restoreVersion__whenByHash__thenSuccess() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);

            // Add more items (creates version 2)
            createDatasetItems(datasetId, 1);

            // When - Restore to v1 by hash
            var restoredVersion = datasetResourceClient.restoreVersion(datasetId, version1.versionHash(),
                    API_KEY, TEST_WORKSPACE);

            // Then - Verify restore succeeded
            assertThat(restoredVersion.itemsTotal()).isEqualTo(2);
        }

        @Test
        @DisplayName("Failure: Restore to non-existent version returns 404")
        void restoreVersion__whenVersionNotFound__then404() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When/Then - Restore to non-existent version
            try (var response = datasetResourceClient.callRestoreVersion(datasetId, "non-existent", API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(404);
            }
        }
    }

    @Nested
    @DisplayName("Apply Dataset Item Changes:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApplyDatasetItemChanges {

        @Test
        @DisplayName("Success: Apply combined changes (add, edit, delete) creates new version")
        void applyChanges__whenCombinedAddEditDelete__thenCreateNewVersion() {
            // Given - Create dataset with initial items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            var originalItems = generateDatasetItems(3);

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(originalItems)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get version 1 and tag it
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items from v1 to obtain their IDs for editing/deleting
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(3);

            var itemToEdit = v1Items.get(0);
            var itemToDelete = v1Items.get(1);
            var itemToKeep = v1Items.get(2);

            // Prepare changes: add 1 new item, edit 1 item, delete 1 item
            var newItem = generateDatasetItems(1).getFirst();
            var editedItem = DatasetItemEdit.builder()
                    .id(itemToEdit.id())
                    .data(Map.of("edited", JsonUtils.getJsonNodeFromString("true"),
                            "description", JsonUtils.getJsonNodeFromString("\"Modified item data\"")))
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .editedItems(List.of(editedItem))
                    .deletedIds(Set.of(itemToDelete.id()))
                    .tags(List.of("v2"))
                    .changeDescription("Combined changes: add, edit, delete")
                    .build();

            // When - Apply changes
            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.tags()).contains("v2", DatasetVersionService.LATEST_TAG);
            assertThat(version2.changeDescription()).isEqualTo("Combined changes: add, edit, delete");
            assertThat(version2.itemsTotal()).isEqualTo(3); // 3 - 1 deleted + 1 added = 3
            assertThat(version2.itemsAdded()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);
            assertThat(version2.itemsDeleted()).isEqualTo(1);

            // Verify v2 items reflect changes
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(3);

            // Verify the edited item has new data
            var editedInV2 = v2Items.stream()
                    .filter(item -> item.datasetItemId().equals(itemToEdit.datasetItemId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Edited item not found in v2"));
            assertThat(editedInV2.data().get("edited")).isNotNull();
            assertThat(editedInV2.data().get("description")).isNotNull();

            // Verify the deleted item is not in v2
            var deletedInV2 = v2Items.stream()
                    .filter(item -> item.datasetItemId().equals(itemToDelete.datasetItemId()))
                    .findFirst();
            assertThat(deletedInV2).isEmpty();

            // Verify the kept item is still in v2
            var keptInV2 = v2Items.stream()
                    .filter(item -> item.datasetItemId().equals(itemToKeep.datasetItemId()))
                    .findFirst();
            assertThat(keptInV2).isPresent();

            // Verify v1 is still intact (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(3);
            assertDatasetItems(v1ItemsAfter, v1Items);
        }

        @Test
        @DisplayName("Error: Apply changes with stale baseVersion returns 409 Conflict")
        void applyChanges__whenBaseVersionIsStale__thenReturn409() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            // Get version 1
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Add more items (auto-creates version 2, so v1 becomes stale)
            createDatasetItems(datasetId, 1);

            // When - Try to apply changes with stale baseVersion (v1 instead of v2)
            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id()) // Stale version
                    .addedItems(List.of(generateDatasetItems(1).getFirst()))
                    .tags(List.of("v3"))
                    .changeDescription("Should fail - stale base version")
                    .build();

            try (var response = datasetResourceClient.callApplyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE)) {

                // Then - Should return 409 Conflict
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                var error = response.readEntity(ErrorMessage.class);
                assertThat(error.errors()).anyMatch(msg -> msg.toLowerCase().contains("base version")
                        || msg.toLowerCase().contains("conflict"));
            }
        }

        @Test
        @DisplayName("Success: Apply changes with stale baseVersion but override=true succeeds")
        void applyChanges__whenBaseVersionIsStaleButOverride__thenSucceed() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            // Get version 1
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Add more items (auto-creates version 2, so v1 becomes stale)
            createDatasetItems(datasetId, 1);

            // When - Apply changes with stale baseVersion but override=true
            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id()) // Stale version, but override=true
                    .addedItems(List.of(generateDatasetItems(1).getFirst()))
                    .tags(List.of("v3-override"))
                    .changeDescription("Override stale base version")
                    .build();

            var version3 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, true, API_KEY, TEST_WORKSPACE);

            // Then - Should succeed with override
            assertThat(version3.id()).isNotEqualTo(version1.id());
            assertThat(version3.tags()).contains("v3-override", DatasetVersionService.LATEST_TAG);
            assertThat(version3.changeDescription()).isEqualTo("Override stale base version");
            // When overriding, changes are applied to the stale baseVersion (v1)
            // v1 had 2 items + 1 added = 3 items
            assertThat(version3.itemsTotal()).isEqualTo(3);
        }

        @Test
        @DisplayName("Error: Apply changes to non-existent dataset returns 404")
        void applyChanges__whenDatasetNotFound__thenReturn404() {
            // Given - Non-existent dataset ID
            var nonExistentDatasetId = UUID.randomUUID();
            var someVersionId = UUID.randomUUID();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(someVersionId)
                    .addedItems(List.of(generateDatasetItems(1).getFirst()))
                    .build();

            // When
            try (var response = datasetResourceClient.callApplyDatasetItemChanges(
                    nonExistentDatasetId, changes, false, API_KEY, TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Error: Apply changes with non-existent baseVersion returns 404")
        void applyChanges__whenBaseVersionNotFound__thenReturn404() {
            // Given - Create dataset (auto-creates version)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            var nonExistentVersionId = UUID.randomUUID();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(nonExistentVersionId) // Non-existent version
                    .addedItems(List.of(generateDatasetItems(1).getFirst()))
                    .build();

            // When
            try (var response = datasetResourceClient.callApplyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE)) {

                // Then
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Success: Added and edited items appear before unchanged items in ordering")
        void applyChanges__whenAddingAndEditing__thenNewItemsAppearFirst() {
            // Given - Create dataset with 3 original items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            var originalItems = generateDatasetItems(3);

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(originalItems)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get version 1 and tag it
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items from v1 to obtain their IDs for editing
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(3);

            var itemToEdit = v1Items.get(0); // Will be edited
            var unchangedItem1 = v1Items.get(1); // Will remain unchanged
            var unchangedItem2 = v1Items.get(2); // Will remain unchanged

            // Prepare changes: add 1 new item, edit 1 item
            var newItem = generateDatasetItems(1).getFirst();

            var editedItem = DatasetItemEdit.builder()
                    .id(itemToEdit.id())
                    .data(Map.of("edited", JsonUtils.getJsonNodeFromString("true"),
                            "description", JsonUtils.getJsonNodeFromString("\"Modified item data\"")))
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .changeDescription("Add and edit items - testing ordering")
                    .build();

            // When - Apply changes
            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created with correct item count
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(4); // 3 original + 1 added
            assertThat(version2.itemsAdded()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);

            // Verify v2 items ordering: added and edited items should appear before unchanged items
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(4);

            // Extract actual ordering of datasetItemIds from v2
            var actualOrder = v2Items.stream()
                    .map(DatasetItem::datasetItemId)
                    .toList();

            // Find the newly added item in v2 (it won't be in v1)
            var v1ItemIds = v1Items.stream()
                    .map(DatasetItem::datasetItemId)
                    .toList();

            var addedItemId = v2Items.stream()
                    .filter(item -> !v1ItemIds.contains(item.datasetItemId()))
                    .map(DatasetItem::id)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Added item not found in v2"));

            // Expected order: added item first, edited item second, then unchanged items in their original order
            // Unchanged items should maintain their order from v1
            var expectedOrder = List.of(
                    addedItemId,
                    itemToEdit.datasetItemId(),
                    unchangedItem1.datasetItemId(),
                    unchangedItem2.datasetItemId());

            // Verify ordering matches expected
            assertThat(actualOrder)
                    .as("Items should be ordered: added, edited, then unchanged in their original v1 order")
                    .isEqualTo(expectedOrder);

            // Verify the edited item has the new data
            var editedInV2 = v2Items.stream()
                    .filter(item -> item.datasetItemId().equals(itemToEdit.datasetItemId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Edited item not found in v2"));
            assertThat(editedInV2.data().get("edited")).isNotNull();
            assertThat(editedInV2.data().get("description")).isNotNull();
        }

        @Test
        @DisplayName("OPIK-6390: unchanged items survive when base version items_total has drifted")
        void applyChanges__whenBaseVersionItemsTotalIsStale__thenUnchangedItemsArePreserved() {
            // Reproducer for OPIK-6390. In prod, dataset_versions.items_total drifted below the
            // actual ClickHouse row count for the base version. The next applyDeltaChanges call
            // sized its unchanged-UUID pool off that stale value, causing the copy step to assign
            // empty ids to overflowing rows; under ReplacingMergeTree those rows then collapsed
            // and items disappeared. The fix routes the pool size through a live ClickHouse count
            // (and the COPY query falls back to generateUUIDv7 for any residual overflow), so the
            // new version must still contain every item.

            // Given: dataset with 5 items in v1.
            var datasetId = createDataset(UUID.randomUUID().toString());
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(5))
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);
            var v1 = getLatestVersion(datasetId);
            assertThat(v1.itemsTotal()).isEqualTo(5);

            // Capture v1 items in full so we can assert v2 preserves the same logical items
            // with all fields intact, not just by stable id.
            var v1Items = datasetResourceClient
                    .getDatasetItems(datasetId, 1, 20, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(v1Items).hasSize(5);

            // Simulate the drift observed in prod: corrupt items_total directly in MySQL while
            // leaving the 5 ClickHouse rows intact. Reproduces the exact precondition under which
            // the silent data loss occurs.
            mySqlTemplate.inTransaction(WRITE, handle -> {
                int updated = handle.createUpdate(
                        "UPDATE dataset_versions SET items_total = 1 WHERE id = :version_id AND workspace_id = :workspace_id")
                        .bind("version_id", v1.id().toString())
                        .bind("workspace_id", WORKSPACE_ID)
                        .execute();
                assertThat(updated).isEqualTo(1);
                return null;
            });

            // When: apply a +1 add on top of the (corrupted-total) v1.
            var addedItem = generateDatasetItems(1).getFirst();
            var changes = DatasetItemChanges.builder()
                    .baseVersion(v1.id())
                    .addedItems(List.of(addedItem))
                    .build();
            var v2 = datasetResourceClient.applyDatasetItemChanges(datasetId, changes, false, API_KEY,
                    TEST_WORKSPACE);

            // Then: all 5 carried-over items plus the new one survive.
            assertThat(v2.itemsTotal()).isEqualTo(6);

            var v2Items = datasetResourceClient
                    .getDatasetItems(datasetId, 1, 20, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(v2Items).hasSize(6);

            // Every v1 item must appear in v2 with the same fields. id changes per version, so
            // the helper ignores it and compares the rest of the entity.
            assertDatasetItemsContain(v2Items, v1Items);
        }

        @Test
        @DisplayName("Success: concurrent first versions of adjacent datasets all succeed")
        void applyChanges__whenConcurrentFirstVersions__thenAllCreated() throws Exception {
            // Datasets created back to back get adjacent UUIDv7 ids, so their first 'latest' tags
            // contend on the same dataset_version_tags index gap.
            int datasetCount = 20;
            List<UUID> datasetIds = IntStream.range(0, datasetCount)
                    .mapToObj(i -> createDataset(UUID.randomUUID().toString()))
                    .toList();
            var changes = DatasetItemChanges.builder().build();

            ExecutorService executor = Executors.newFixedThreadPool(datasetCount);
            CyclicBarrier barrier = new CyclicBarrier(datasetCount);
            List<Integer> actualStatuses;
            try {
                var futures = datasetIds.stream()
                        .map(datasetId -> CompletableFuture.supplyAsync(() -> {
                            try {
                                barrier.await(30, TimeUnit.SECONDS);
                            } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                                throw new IllegalStateException(e);
                            }
                            try (var response = datasetResourceClient.callApplyDatasetItemChanges(
                                    datasetId, changes, true, API_KEY, TEST_WORKSPACE)) {
                                return response.getStatus();
                            }
                        }, executor))
                        .toList();
                actualStatuses = futures.stream().map(CompletableFuture::join).toList();
            } finally {
                executor.shutdown();
                executor.awaitTermination(30, TimeUnit.SECONDS);
            }

            var expectedStatuses = Collections.nCopies(datasetCount, HttpStatus.SC_CREATED);
            assertThat(actualStatuses).isEqualTo(expectedStatuses);
        }
    }

    @Nested
    @DisplayName("Delete Items With Versioning:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteItemsWithVersioning {

        @Test
        @DisplayName("Success: Delete items creates new version without deleted items")
        void deleteItems__whenVersioningEnabled__thenCreateNewVersionWithoutDeletedItems() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 5);

            // Get version 1 and tag it
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items from v1 to identify item to delete
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(5);

            var itemToDelete = v1Items.getFirst();

            // When - Delete one item
            deleteDatasetItem(itemToDelete.id());

            // Then - Verify a new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            // Verify the new version has 4 items (5 - 1 deleted)
            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(4);
            assertThat(version2.itemsDeleted()).isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsModified()).isEqualTo(0);

            // Verify v1 still has 5 items (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(5);

            // Verify v2 (latest) has 4 items and doesn't contain the deleted item
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(4);
            assertThat(v2Items.stream().map(DatasetItem::datasetItemId))
                    .doesNotContain(itemToDelete.datasetItemId());
        }

        @Test
        @DisplayName("Success: Delete all items leaves empty version")
        void deleteItems__whenAllItemsDeleted__thenCreateEmptyVersion() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            var version1 = getLatestVersion(datasetId);
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            // When - Delete all items
            for (var item : v1Items) {
                deleteDatasetItem(item.id());
            }

            // Then - Verify latest version has 0 items
            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.itemsTotal()).isEqualTo(0);

            // Verify v1 still has 2 items (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(2);

            // Verify latest has 0 items
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).isEmpty();
        }

        @Test
        @DisplayName("Success: Delete by filters creates new version without matching items")
        void deleteItems__whenDeleteByFilters__thenCreateNewVersionWithoutMatchingItems() {
            // Given - Create dataset with items that have specific data values
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create items with different data values to enable filtering
            var item1 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of("category", factory.manufacturePojo(JsonNode.class),
                            "status", factory.manufacturePojo(JsonNode.class)))
                    .build();
            var item2 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of("category", factory.manufacturePojo(JsonNode.class),
                            "status", factory.manufacturePojo(JsonNode.class)))
                    .build();
            var item3 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of("category", factory.manufacturePojo(JsonNode.class),
                            "status", factory.manufacturePojo(JsonNode.class)))
                    .build();

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(item1, item2, item3))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // Tag v1 so we can reference it later
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // When - Delete all items using empty filters with batchGroupId (creates new version)
            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of())
                    .batchGroupId(UUID.randomUUID()) // Provide batchGroupId to create new version
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - Verify a new version was created with 0 items
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(3);

            // Verify v1 still has 3 items (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(3);
        }

        @Test
        @DisplayName("OPIK-6390: createVersionWithDeletion preserves items when base items_total has drifted")
        void deleteItems__whenBaseVersionItemsTotalIsStale__thenUnchangedItemsArePreserved() {
            // Same root cause as the applyDeltaChanges reproducer, but exercising the
            // createVersionWithDeletion path (deleteByItemIdsWithVersion → createVersionWithDeletion).
            // It also routes UUID-pool sizing through versionDao.countRowsInVersion(); if that ever
            // regressed back to DatasetVersion.itemsTotal(), the 4 carried-over items would collapse
            // to NUL-id rows under ReplacingMergeTree and disappear.

            // Given: dataset with 5 items in v1.
            var datasetId = createDataset(UUID.randomUUID().toString());
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(5))
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);
            var v1 = getLatestVersion(datasetId);
            assertThat(v1.itemsTotal()).isEqualTo(5);

            var v1Items = datasetResourceClient
                    .getDatasetItems(datasetId, 1, 20, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(v1Items).hasSize(5);

            var itemToDelete = v1Items.getFirst();
            var expectedSurvivors = v1Items.stream()
                    .filter(item -> !item.datasetItemId().equals(itemToDelete.datasetItemId()))
                    .toList();

            // Corrupt items_total to reproduce the prod drift precondition.
            mySqlTemplate.inTransaction(WRITE, handle -> {
                int updated = handle.createUpdate(
                        "UPDATE dataset_versions SET items_total = 1 WHERE id = :version_id AND workspace_id = :workspace_id")
                        .bind("version_id", v1.id().toString())
                        .bind("workspace_id", WORKSPACE_ID)
                        .execute();
                assertThat(updated).isEqualTo(1);
                return null;
            });

            // When: delete 1 item with a batchGroupId — triggers createVersionWithDeletion.
            deleteDatasetItem(itemToDelete.id());

            // Then: v2 carries over the 4 non-deleted items with all fields intact.
            var v2 = getLatestVersion(datasetId);
            assertThat(v2.id()).isNotEqualTo(v1.id());
            assertThat(v2.itemsTotal()).isEqualTo(4);

            var v2Items = datasetResourceClient
                    .getDatasetItems(datasetId, 1, 20, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(v2Items).hasSize(4);
            assertThat(v2Items.stream().map(DatasetItem::datasetItemId))
                    .doesNotContain(itemToDelete.datasetItemId());

            assertDatasetItemsContain(v2Items, expectedSurvivors);
        }

        @Test
        @DisplayName("Error: Delete with item IDs from different datasets returns 400")
        void deleteItems__whenItemIdsSpanMultipleDatasets__thenReturn400() {
            var dataset1Id = createDataset(UUID.randomUUID().toString());
            createDatasetItems(dataset1Id, 2);
            var dataset1Items = datasetResourceClient.getDatasetItems(
                    dataset1Id, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var dataset2Id = createDataset(UUID.randomUUID().toString());
            createDatasetItems(dataset2Id, 2);
            var dataset2Items = datasetResourceClient.getDatasetItems(
                    dataset2Id, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var mixedIds = Set.of(dataset1Items.getFirst().id(), dataset2Items.getFirst().id());

            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(mixedIds)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            try (var response = datasetResourceClient.callDeleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                                "Cannot operate on items across multiple datasets"));
            }
        }
    }

    @Nested
    @DisplayName("Mutate Latest Version (no batch_group_id):")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class MutateLatestVersion {

        @Test
        @DisplayName("Success: Insert items without batch_group_id mutates latest version")
        void insertItems__whenNoBatchGroupId__thenMutateLatestVersion() {
            // Given - Create dataset with initial items (creates v1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.versionName()).isEqualTo("v1");
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // When - Insert more items without batch_group_id (mutates latest version)
            var newItems = generateDatasetItems(2);
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(newItems)
                    // No batchGroupId - mutates latest version
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Then - Verify no new version was created, v1 was mutated
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id()); // Same version ID
            assertThat(latestVersion.versionName()).isEqualTo("v1");
            assertThat(latestVersion.itemsTotal()).isEqualTo(5); // 3 + 2 = 5

            // Verify all 5 items are present in the latest version
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, latestVersion.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(5);
        }

        @Test
        @DisplayName("Success: Delete items without batch_group_id mutates latest version")
        void deleteItems__whenNoBatchGroupId__thenMutateLatestVersion() {
            // Given - Create dataset with items (creates v1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 5);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.versionName()).isEqualTo("v1");
            assertThat(version1.itemsTotal()).isEqualTo(5);

            // Get items to identify one to delete
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(5);
            var itemToDelete = v1Items.getFirst();

            // When - Delete item without batch_group_id (mutates latest version)
            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(Set.of(itemToDelete.datasetItemId()))
                    // No batchGroupId - mutates latest version
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - Verify no new version was created, v1 was mutated
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id()); // Same version ID
            assertThat(latestVersion.versionName()).isEqualTo("v1");
            assertThat(latestVersion.itemsTotal()).isEqualTo(4); // 5 - 1 = 4
            // A delete moves total and deleted only; the added/modified counters from v1 stay put.
            assertThat(latestVersion.itemsDeleted()).isEqualTo(1);
            assertThat(latestVersion.itemsAdded()).isEqualTo(version1.itemsAdded());
            assertThat(latestVersion.itemsModified()).isEqualTo(version1.itemsModified());

            // Verify only 4 items remain in the latest version
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, latestVersion.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(4);
            assertThat(v1ItemsAfter.stream().map(DatasetItem::datasetItemId))
                    .doesNotContain(itemToDelete.datasetItemId());
        }

        @Test
        @DisplayName("Success: Multiple inserts without batch_group_id accumulate in same version")
        void insertItems__whenMultipleInsertsWithoutBatchGroupId__thenAccumulateInSameVersion() {
            // Given - Create dataset with initial items (creates v1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(2);

            // When - Insert more items twice without batch_group_id (mutates latest version)
            var batch1 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(3))
                    // No batchGroupId
                    .build();
            datasetResourceClient.createDatasetItems(batch1, TEST_WORKSPACE, API_KEY);

            var batch2 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(2))
                    // No batchGroupId
                    .build();
            datasetResourceClient.createDatasetItems(batch2, TEST_WORKSPACE, API_KEY);

            // Then - Verify still only 1 version with all items
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id());
            assertThat(latestVersion.itemsTotal()).isEqualTo(7); // 2 + 3 + 2 = 7
        }

        @Test
        @DisplayName("Success: Insert without batch_group_id on empty dataset creates first version")
        void insertItems__whenNoBatchGroupIdOnEmptyDataset__thenCreateFirstVersion() {
            // Given - Create empty dataset (no items yet)
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When - Insert items without batch_group_id
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(3))
                    // No batchGroupId
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Then - Verify first version was created (no version to mutate, so create one)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.versionName()).isEqualTo("v1");
            assertThat(version1.itemsTotal()).isEqualTo(3);
        }

        @Test
        @DisplayName("Success: Delete without batch_group_id on empty dataset does nothing")
        void deleteItems__whenNoBatchGroupIdOnEmptyDataset__thenDoNothing() {
            // Given - Create empty dataset (no items yet)
            var datasetId = createDataset(UUID.randomUUID().toString());

            // When - Delete items without batch_group_id (no items to delete)
            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(Set.of(UUID.randomUUID()))
                    // No batchGroupId
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - Verify no version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).isEmpty();
        }

        @Test
        @DisplayName("Success: Update items without batch_group_id mutates latest version (no duplicates)")
        void insertItems__whenUpdatingSameItemsWithoutBatchGroupId__thenMutateLatestVersionNoDuplicates() {
            // Given - Create dataset with initial items (creates v1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = generateDatasetItems(5);

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    // No batchGroupId - mutates latest version
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(5);

            // Get the items to preserve their IDs
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(5);

            // When - Update the same items with new data (same IDs, different data)
            var updatedItems = v1Items.stream()
                    .map(item -> DatasetItem.builder()
                            .id(item.id()) // Preserve the ID
                            .datasetItemId(item.datasetItemId()) // Preserve stable ID
                            .source(item.source())
                            .data(Map.of("updated", JsonUtils.getJsonNodeFromString("true"),
                                    "newField", JsonUtils.getJsonNodeFromString("\"new value\"")))
                            .build())
                    .toList();

            var updatedBatch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(updatedItems)
                    // No batchGroupId - mutates latest version
                    .build();
            datasetResourceClient.createDatasetItems(updatedBatch, TEST_WORKSPACE, API_KEY);

            // Then - Verify still only 1 version (mutated, not new version)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id()); // Same version ID
            assertThat(latestVersion.itemsTotal()).isEqualTo(5); // Still 5 items (no duplicates)

            // Verify the items have the updated data
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, latestVersion.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).hasSize(5); // No duplicates

            // Verify all items have the updated data
            for (var item : latestItems) {
                assertThat(item.data()).containsKey("updated");
                assertThat(item.data()).containsKey("newField");
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Insert Classification Counts")
    class InsertClassificationCounts {

        @Test
        @DisplayName("Success: Re-inserting existing items counts them as modified, not added")
        void insertItems__whenItemsAlreadyExistInVersion__thenCountedAsModifiedNotAdded() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(5))
                    .build(), TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1)
                    .extracting(DatasetVersion::itemsTotal, DatasetVersion::itemsAdded, DatasetVersion::itemsModified)
                    .containsExactly(5, 5, 0);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            // Re-insert 3 of the existing items (updates) alongside 2 brand-new ones
            var mixedItems = new ArrayList<DatasetItem>();
            v1Items.stream().limit(3)
                    .map(item -> DatasetItem.builder()
                            .id(item.id())
                            .datasetItemId(item.datasetItemId())
                            .source(item.source())
                            .data(Map.of("updated", JsonUtils.getJsonNodeFromString("true")))
                            .build())
                    .forEach(mixedItems::add);
            mixedItems.addAll(generateDatasetItems(2));

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(mixedItems)
                    .build(), TEST_WORKSPACE, API_KEY);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id());
            assertThat(latestVersion)
                    .extracting(DatasetVersion::itemsTotal, DatasetVersion::itemsAdded, DatasetVersion::itemsModified)
                    .containsExactly(7, 7, 3);
        }

        @Test
        @DisplayName("Success: Duplicate stable id within one batch increments added by one")
        void insertItems__whenBatchContainsDuplicateStableId__thenCountedOnce() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(2))
                    .build(), TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(2);

            // Same stable id appearing twice in one batch must count as a single new item.
            // The stable id must be supplied via `id`: `datasetItemId` is READ_ONLY on the write view
            // and is derived from `id` server-side.
            var duplicatedId = ID_GENERATOR.generateId();
            var duplicateBatch = List.of(
                    DatasetItem.builder()
                            .id(duplicatedId)
                            .source(DatasetItemSource.SDK)
                            .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"first\"")))
                            .build(),
                    DatasetItem.builder()
                            .id(duplicatedId)
                            .source(DatasetItemSource.SDK)
                            .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"second\"")))
                            .build());

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(duplicateBatch)
                    .build(), TEST_WORKSPACE, API_KEY);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id());
            assertThat(latestVersion)
                    .extracting(DatasetVersion::itemsTotal, DatasetVersion::itemsAdded, DatasetVersion::itemsModified)
                    .containsExactly(3, 3, 0);
        }

        @Test
        @DisplayName("Success: Multi-batch insert into existing version accumulates counts correctly")
        void insertItems__whenMultipleBatchesIntoExistingVersion__thenCountsAccumulate() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(10))
                    .build(), TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);

            for (int i = 0; i < 3; i++) {
                datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                        .datasetId(datasetId)
                        .items(generateDatasetItems(10))
                        .build(), TEST_WORKSPACE, API_KEY);
            }

            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            var latestVersion = getLatestVersion(datasetId);
            assertThat(latestVersion.id()).isEqualTo(version1.id());
            assertThat(latestVersion)
                    .extracting(DatasetVersion::itemsTotal, DatasetVersion::itemsAdded, DatasetVersion::itemsModified)
                    .containsExactly(40, 40, 0);
        }
    }

    @Nested
    @DisplayName("Get Items Response Structure:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetItemsResponseStructure {

        @Test
        @DisplayName("Success: GET items response includes columns metadata for versioned items")
        void getItems__whenVersioningEnabled__thenIncludesColumnsMetadata() {
            // Given - Create dataset with items that have specific data fields
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create items with known data fields to test columns extraction
            var item1 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of(
                            "input", JsonUtils.readTree("{\"query\": \"test query\"}"),
                            "output", JsonUtils.readTree("{\"response\": \"test response\"}"),
                            "score", JsonUtils.readTree("0.95")))
                    .build();
            var item2 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of(
                            "input", JsonUtils.readTree("{\"query\": \"another query\"}"),
                            "tags", JsonUtils.readTree("[\"tag1\", \"tag2\"]")))
                    .build();

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(item1, item2))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // When - Get items from the latest version
            var itemPage = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE);

            // Then - Verify columns are populated (not empty)
            assertThat(itemPage.columns()).isNotNull();
            assertThat(itemPage.columns()).isNotEmpty();

            // Verify expected column names are present
            var columnNames = itemPage.columns().stream()
                    .map(Column::name)
                    .toList();
            assertThat(columnNames).contains("input", "output");
        }

        @Test
        @DisplayName("Success: GET single item by stable id works with versioning")
        void getItemById__whenUsingIdFromApiResponse__thenReturnsItem() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);

            // Get items from the latest version
            var items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(items).hasSize(3);

            var itemFromList = items.getFirst();
            var itemId = itemFromList.id();

            // When - Get single item by id (stable dataset_item_id)
            var fetchedItem = datasetResourceClient.getDatasetItem(itemId, API_KEY, TEST_WORKSPACE);

            // Then - Verify item is returned correctly
            assertThat(fetchedItem).isNotNull();
            assertThat(fetchedItem.id()).isEqualTo(itemId);
            assertThat(fetchedItem.datasetItemId()).isEqualTo(fetchedItem.id());
            assertThat(fetchedItem.datasetId()).isEqualTo(datasetId);
        }

        @Test
        @DisplayName("Success: GET datasets list shows correct item count from latest version")
        void getDatasets__whenVersioningEnabled__thenItemsCountFromLatestVersion() {
            // Given - Create dataset with initial items (creates version 1 with 3 items)
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 3);

            // Verify initial count
            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // Get the dataset from list API and verify items count
            var datasetsPage = datasetResourceClient.getDatasets(TEST_WORKSPACE, API_KEY);
            var dataset = datasetsPage.content().stream()
                    .filter(d -> d.id().equals(datasetId))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Dataset not found in list"));
            assertThat(dataset.datasetItemsCount()).isEqualTo(3L);
            assertThat(dataset.latestVersion()).isNotNull();
            assertThat(dataset.latestVersion().versionName()).isEqualTo("v1");

            // Now delete an item via applyDeltaChanges (creates version 2 with 2 items)
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            var itemToDelete = v1Items.getFirst();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .deletedIds(Set.of(itemToDelete.id()))
                    .changeDescription("Delete one item")
                    .build();
            datasetResourceClient.applyDatasetItemChanges(datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            // When - Get datasets list again
            var datasetsPageAfter = datasetResourceClient.getDatasets(TEST_WORKSPACE, API_KEY);

            // Then - Dataset should show 2 items (from latest version, not legacy table)
            var datasetAfter = datasetsPageAfter.content().stream()
                    .filter(d -> d.id().equals(datasetId))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Dataset not found in list after update"));
            assertThat(datasetAfter.datasetItemsCount()).isEqualTo(2L);
            assertThat(datasetAfter.latestVersion()).isNotNull();
            assertThat(datasetAfter.latestVersion().versionName()).isEqualTo("v2");

            // Verify latest version has 2 items
            var version2 = getLatestVersion(datasetId);
            assertThat(version2.itemsTotal()).isEqualTo(2);
        }

        @Test
        @DisplayName("Success: GET datasets list returns correct latest version across many versions and multiple datasets")
        void getDatasets__whenManyVersions__thenLatestVersionNameTagsAndIdCorrect() {
            // Given - two datasets with different version counts so the latest version's name
            // (= total version count) is unambiguous and an off-by-one or wrong-dataset join
            // would be caught.
            int dataset1Versions = 5;
            int dataset2Versions = 3;

            var dataset1Id = createDataset(UUID.randomUUID().toString());
            IntStream.range(0, dataset1Versions).forEach(i -> createDatasetItems(dataset1Id, 1));

            var dataset2Id = createDataset(UUID.randomUUID().toString());
            IntStream.range(0, dataset2Versions).forEach(i -> createDatasetItems(dataset2Id, 1));

            var latest1 = getLatestVersion(dataset1Id);
            var latest2 = getLatestVersion(dataset2Id);
            assertThat(latest1.versionName()).isEqualTo("v" + dataset1Versions);
            assertThat(latest2.versionName()).isEqualTo("v" + dataset2Versions);

            var expectedSummary1 = toSummary(latest1);
            var expectedSummary2 = toSummary(latest2);

            // When - the datasets list endpoint resolves the latest version per dataset
            var datasetsPage = datasetResourceClient.getDatasets(TEST_WORKSPACE, API_KEY);

            // Then - each dataset reports its own latest version as a full summary object
            assertThat(datasetsPage.content())
                    .filteredOn(d -> d.id().equals(dataset1Id))
                    .singleElement()
                    .extracting(Dataset::latestVersion)
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSummary1);

            assertThat(datasetsPage.content())
                    .filteredOn(d -> d.id().equals(dataset2Id))
                    .singleElement()
                    .extracting(Dataset::latestVersion)
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .isEqualTo(expectedSummary2);
        }

        private DatasetVersionSummary toSummary(DatasetVersion version) {
            return DatasetVersionSummary.builder()
                    .id(version.id())
                    .versionHash(version.versionHash())
                    .versionName(version.versionName())
                    .changeDescription(version.changeDescription())
                    .tags(version.tags())
                    .build();
        }

        @Test
        @DisplayName("Success: Filter versioned dataset items by data field")
        void getItems__whenFilteringVersionedItems__thenReturnMatchingItems() {
            // Given - Create dataset with items that have specific data fields
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create items with different descriptions
            var item1 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of(
                            "Name", JsonUtils.readTree("\"Cat\""),
                            "Description", JsonUtils.readTree("\"Cat looking at camera\"")))
                    .build();
            var item2 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of(
                            "Name", JsonUtils.readTree("\"Dog\""),
                            "Description", JsonUtils.readTree("\"Dog at the garden\"")))
                    .build();
            var item3 = DatasetItem.builder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .data(Map.of(
                            "Name", JsonUtils.readTree("\"Bird\""),
                            "Description", JsonUtils.readTree("\"Blue jay perched on a wooden fence\"")))
                    .build();

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(item1, item2, item3))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Ensure version is created
            getLatestVersion(datasetId);

            // When - Filter by Description field that does NOT contain "Dog"
            var filter = new DatasetItemFilter(DatasetItemField.DATA, Operator.NOT_CONTAINS, "Description", "Dog");
            var filteredItems = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY,
                    TEST_WORKSPACE);

            // Then - Should return only items without "Dog" in Description (Cat and Bird)
            assertThat(filteredItems.content()).hasSize(2);
            assertThat(filteredItems.total()).isEqualTo(2);

            // Verify all returned items have the expected structure and properties
            filteredItems.content().forEach(item -> {
                assertThat(item.id()).isNotNull();
                assertThat(item.source()).isEqualTo(DatasetItemSource.MANUAL);
                assertThat(item.data()).isNotNull();
                assertThat(item.data()).containsKeys("Name", "Description");
                assertThat(item.createdAt()).isNotNull();
                assertThat(item.lastUpdatedAt()).isNotNull();
            });

            // Verify the returned items are Cat and Bird (filter worked correctly)
            // Note: JsonNode toString() includes escaped quotes for string values
            var names = filteredItems.content().stream()
                    .map(item -> item.data().get("Name").toString())
                    .toList();
            assertThat(names).containsExactlyInAnyOrder("\"\\\"Cat\\\"\"", "\"\\\"Bird\\\"\"");

            var descriptions = filteredItems.content().stream()
                    .map(item -> item.data().get("Description").toString())
                    .toList();
            assertThat(descriptions)
                    .containsExactlyInAnyOrder(
                            "\"\\\"Cat looking at camera\\\"\"",
                            "\"\\\"Blue jay perched on a wooden fence\\\"\"");

            // Verify Dog item is not in the results
            assertThat(names).doesNotContain("Dog");
            assertThat(descriptions).noneMatch(desc -> desc.contains("Dog"));
        }
    }

    @Nested
    @DisplayName("Patch Items With Versioning:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class PatchItemsWithVersioning {

        @Test
        @DisplayName("Success: Patch single item creates new version with edit")
        void patchItem__whenVersioningEnabled__thenCreateNewVersionWithEdit() {
            // Given - Create dataset with items (auto-creates version 1)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // Tag v1 for later reference
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get first item to patch
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            var itemToPatch = v1Items.getFirst();

            // When - Patch the item with new data
            var newData = Map.of("patched", factory.manufacturePojo(JsonNode.class));
            var patchItem = DatasetItem.builder()
                    .data(newData)
                    .build();
            datasetResourceClient.patchDatasetItem(itemToPatch.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(3); // Same count, just edited
            assertThat(version2.itemsModified()).isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(0);

            // Verify v1 still has original data (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1ItemsAfter).hasSize(3);
            var originalItem = v1ItemsAfter.stream()
                    .filter(i -> i.datasetItemId().equals(itemToPatch.datasetItemId()))
                    .findFirst().orElseThrow();
            assertThat(originalItem.data()).isEqualTo(itemToPatch.data());

            // Verify latest version has patched data
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).hasSize(3);
            var patchedItem = latestItems.stream()
                    .filter(i -> i.datasetItemId().equals(itemToPatch.datasetItemId()))
                    .findFirst().orElseThrow();
            assertThat(patchedItem.data()).isEqualTo(newData);
        }

        @Test
        @DisplayName("Success: Tagging items creates new version with modified count in change summary")
        void batchUpdate__whenTaggingItems__thenChangeSummaryShowsModified() {
            // Given - Create dataset with items (no tags initially)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items to update
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            // Select 1 item to tag (using row ID)
            var itemToTag = Set.of(v1Items.get(0).id());

            // When - Batch update to add tags to one item
            var newTags = Set.of("important");
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(itemToTag)
                    .update(DatasetItemUpdate.builder().tags(newTags).build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created with correct change summary
            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(3);
            assertThat(version2.itemsModified()).as("Tagged item should be counted as modified").isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(0);

            // Verify the tagged item has the new tag
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            var taggedItem = v2Items.stream()
                    .filter(item -> item.datasetItemId().equals(v1Items.get(0).datasetItemId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(taggedItem.tags()).containsExactly("important");
        }

        @Test
        @DisplayName("Success: Batch update creates new version with edits")
        void batchUpdate__whenVersioningEnabled__thenCreateNewVersionWithEdits() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 5);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(5);

            // Tag v1 for later reference
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Get items to update
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            var itemsToUpdate = Set.of(
                    v1Items.get(0).id(),
                    v1Items.get(1).id(),
                    v1Items.get(2).id());

            // Keep track of stable IDs for verification
            var stableIdsToUpdate = Set.of(
                    v1Items.get(0).datasetItemId(),
                    v1Items.get(1).datasetItemId(),
                    v1Items.get(2).datasetItemId());

            // When - Batch update with new tags
            var newTags = Set.of("batch-updated", "test-tag");
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(itemsToUpdate)
                    .update(DatasetItemUpdate.builder().tags(newTags).build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(5);

            // Verify v1 items don't have the new tags (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            for (var item : v1ItemsAfter) {
                if (item.tags() != null) {
                    assertThat(item.tags()).doesNotContain("batch-updated");
                }
            }

            // Verify latest version has updated tags on the 3 items
            // Note: Compare using datasetItemId (stable ID) since row IDs change across versions
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            int updatedCount = 0;
            for (var item : latestItems) {
                if (stableIdsToUpdate.contains(item.datasetItemId())) {
                    assertThat(item.tags()).containsAll(newTags);
                    updatedCount++;
                }
            }
            assertThat(updatedCount).isEqualTo(3);
        }

        @Test
        @DisplayName("Success: Batch update by filters creates new version with edits")
        void batchUpdateByFilters__whenVersioningEnabled__thenCreateNewVersionWithEdits() {
            // Given - Create dataset with items having different tags
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create items with specific tags for filtering
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("filter-me", "tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("filter-me", "tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("keep-me", "tag3"))
                    .build();
            var item4 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("filter-me", "tag4"))
                    .build();
            var item5 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("keep-me", "tag5"))
                    .build();

            var batch = DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(item1, item2, item3, item4, item5)).batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(5);

            // Tag v1 for later reference
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // When - Batch update by filters (update items with "filter-me" tag)
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "filter-me");

            var newTags = Set.of("batch-updated-by-filter", "new-tag");
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder().tags(newTags).build())
                    .mergeTags(true) // Merge tags (note: for filter-based updates, mergeTags is always true per DatasetItemBatchUpdate accessor)
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(5);

            // Verify v1 items still have original tags (immutable)
            var v1ItemsAfter = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            int v1FilterMeCount = 0;
            for (var item : v1ItemsAfter) {
                if (item.tags() != null && item.tags().contains("filter-me")) {
                    v1FilterMeCount++;
                    assertThat(item.tags()).doesNotContain("batch-updated-by-filter");
                }
            }
            assertThat(v1FilterMeCount).isEqualTo(3); // 3 items had "filter-me" tag

            // Verify latest version has updated tags only on filtered items
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            int updatedCount = 0;
            int unchangedCount = 0;
            for (var item : latestItems) {
                if (item.tags() != null) {
                    if (item.tags().contains("batch-updated-by-filter")) {
                        // These are the items that matched the filter - tags should be merged
                        assertThat(item.tags()).containsAll(newTags);
                        assertThat(item.tags()).contains("filter-me"); // Original tags preserved (merged)
                        updatedCount++;
                    } else if (item.tags().contains("keep-me")) {
                        // These items should remain unchanged
                        assertThat(item.tags()).doesNotContain("batch-updated-by-filter");
                        unchangedCount++;
                    }
                }
            }
            assertThat(updatedCount).isEqualTo(3); // 3 items matched the filter
            assertThat(unchangedCount).isEqualTo(2); // 2 items were not filtered
        }

        @Test
        @DisplayName("Batch update with EMPTY filters should update ALL items (select all)")
        void batchUpdateByEmptyFilters__shouldUpdateAllItems() {
            // Given - Create dataset with items having different tags
            var datasetId = createDataset(UUID.randomUUID().toString());

            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .datasetItemId(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .datasetItemId(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .datasetItemId(null)
                    .source(DatasetItemSource.MANUAL)
                    .traceId(null)
                    .spanId(null)
                    .tags(Set.of("tag3"))
                    .build();

            var batch = DatasetItemBatch.builder().datasetId(datasetId).items(List.of(item1, item2, item3))
                    .batchGroupId(UUID.randomUUID()).build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // When - Batch update with EMPTY filters (should select ALL items)
            var newTag = "all-items-tag";
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of()) // Empty filters = select all items
                    .update(DatasetItemUpdate.builder().tags(Set.of(newTag)).build())
                    .mergeTags(true)
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created with ALL items updated
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(3);

            // Verify ALL items in latest version have the new tag (merged with existing tags)
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            assertThat(latestItems).hasSize(3);
            for (var item : latestItems) {
                assertThat(item.tags()).contains(newTag); // All items should have the new tag
                // Original tags should be preserved (merge behavior)
                assertThat(item.tags().size()).isGreaterThan(1); // Should have both old and new tags
            }

            // Specifically verify each item
            var itemsWithTag1 = latestItems.stream()
                    .filter(i -> i.tags().contains("tag1"))
                    .toList();
            var itemsWithTag2 = latestItems.stream()
                    .filter(i -> i.tags().contains("tag2"))
                    .toList();
            var itemsWithTag3 = latestItems.stream()
                    .filter(i -> i.tags().contains("tag3"))
                    .toList();

            assertThat(itemsWithTag1).hasSize(1);
            assertThat(itemsWithTag1.get(0).tags()).containsExactlyInAnyOrder("tag1", newTag);

            assertThat(itemsWithTag2).hasSize(1);
            assertThat(itemsWithTag2.get(0).tags()).containsExactlyInAnyOrder("tag2", newTag);

            assertThat(itemsWithTag3).hasSize(1);
            assertThat(itemsWithTag3.get(0).tags()).containsExactlyInAnyOrder("tag3", newTag);
        }

        @Test
        @DisplayName("Error: Batch update with item IDs from different datasets returns 400")
        void batchUpdate__whenItemIdsSpanMultipleDatasets__thenReturn400() {
            var dataset1Id = createDataset(UUID.randomUUID().toString());
            createDatasetItems(dataset1Id, 2);
            var dataset1Items = datasetResourceClient.getDatasetItems(
                    dataset1Id, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var dataset2Id = createDataset(UUID.randomUUID().toString());
            createDatasetItems(dataset2Id, 2);
            var dataset2Items = datasetResourceClient.getDatasetItems(
                    dataset2Id, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var mixedIds = Set.of(dataset1Items.getFirst().id(), dataset2Items.getFirst().id());

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(mixedIds)
                    .update(DatasetItemUpdate.builder().tags(Set.of("test")).build())
                    .build();
            try (var response = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                                "Cannot operate on items across multiple datasets"));
            }
        }

        @Test
        @DisplayName("an item updated in place in a copied version keeps its update in the next copied version")
        void putItem__whenUpdatedInPlaceInCopiedVersion__thenNextVersionKeepsUpdate() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            var pickedInput = RandomStringUtils.secure().nextAlphanumeric(32);
            Map<String, JsonNode> pickData = Map.of("input", TextNode.valueOf(pickedInput));
            var oldData = randomData();
            var newData = randomData();
            var base = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null).source(DatasetItemSource.MANUAL).traceId(null).spanId(null).build();
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().data(pickData).build(), base.toBuilder().data(oldData).build()))
                    .build(), TEST_WORKSPACE, API_KEY);
            var target = datasetResourceClient.getDatasetItems(datasetId, 1, 10, DatasetVersionService.LATEST_TAG,
                    API_KEY, TEST_WORKSPACE).content().stream()
                    .filter(i -> i.data().equals(oldData)).findFirst().orElseThrow();

            // V2: a filtered batch update copies the items it doesn't match, the target among them
            var tagPicked = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of(DatasetItemFilter.builder().field(DatasetItemField.DATA).key("input")
                            .operator(Operator.CONTAINS).value(pickedInput).build()))
                    .update(DatasetItemUpdate.builder().tags(Set.of("v2")).build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(tagPicked, API_KEY, TEST_WORKSPACE);

            // Update the target in place in the latest version (no batch_group_id)
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().id(target.datasetItemId()).data(newData).build()))
                    .build(), TEST_WORKSPACE, API_KEY);
            assertThat(latestDataOf(datasetId, target.datasetItemId())).isEqualTo(newData);

            // V3: another filtered batch update copies the target again
            datasetResourceClient.batchUpdateDatasetItems(
                    tagPicked.toBuilder().update(DatasetItemUpdate.builder().tags(Set.of("v3")).build()).build(),
                    API_KEY, TEST_WORKSPACE);

            assertThat(latestDataOf(datasetId, target.datasetItemId())).isEqualTo(newData);
        }

        @Test
        @DisplayName("an update sent in a later request of a batch group survives the next version")
        void putItems__whenUpdateIsInLaterRequestOfBatchGroup__thenNextVersionKeepsUpdate() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            var oldData = randomData();
            var newData = randomData();
            var base = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null).source(DatasetItemSource.MANUAL).traceId(null).spanId(null).build();
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().data(oldData).build()))
                    .batchGroupId(UUID.randomUUID()).build(), TEST_WORKSPACE, API_KEY);
            var target = datasetResourceClient.getDatasetItems(datasetId, 1, 10, DatasetVersionService.LATEST_TAG,
                    API_KEY, TEST_WORKSPACE).content().getFirst();

            // One upload split in two requests, as the SDKs send more than 1,000 items:
            // the first request creates the group's version, the second one updates the existing item
            var groupId = UUID.randomUUID();
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().data(randomData()).build()))
                    .batchGroupId(groupId).build(), TEST_WORKSPACE, API_KEY);
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().id(target.datasetItemId()).data(newData).build()))
                    .batchGroupId(groupId).build(), TEST_WORKSPACE, API_KEY);
            assertThat(latestDataOf(datasetId, target.datasetItemId())).isEqualTo(newData);

            // The next upload creates the next version
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(base.toBuilder().data(randomData()).build()))
                    .batchGroupId(UUID.randomUUID()).build(), TEST_WORKSPACE, API_KEY);

            assertThat(latestDataOf(datasetId, target.datasetItemId())).isEqualTo(newData);
        }

        private Map<String, JsonNode> randomData() {
            return Map.of("input", TextNode.valueOf(RandomStringUtils.secure().nextAlphanumeric(32)));
        }

        private Map<String, JsonNode> latestDataOf(UUID datasetId, UUID datasetItemId) {
            return datasetResourceClient.getDatasetItems(datasetId, 1, 10, DatasetVersionService.LATEST_TAG,
                    API_KEY, TEST_WORKSPACE).content().stream()
                    .filter(i -> i.datasetItemId().equals(datasetItemId))
                    .findFirst().orElseThrow().data();
        }
    }

    @Nested
    @DisplayName("Create Items From Traces/Spans With Versioning:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateFromTracesAndSpans {

        private final com.fasterxml.uuid.impl.TimeBasedEpochGenerator traceIdGenerator = com.fasterxml.uuid.Generators
                .timeBasedEpochGenerator();

        @Test
        @DisplayName("Success: Create dataset items from traces creates new version")
        void createFromTraces__whenVersioningEnabled__thenCreateNewVersion() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create some initial items to establish version 1
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(2);

            // Tag version 1
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Create traces using proper client helpers
            String projectName = traceIdGenerator.generate().toString();
            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"prompt\": \"test prompt 1\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"test response 1\"}"))
                    .tags(Set.of("trace-tag1"))
                    .build();

            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"prompt\": \"test prompt 2\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"test response 2\"}"))
                    .tags(Set.of("trace-tag2"))
                    .build();

            traceResourceClient.createTrace(trace1, API_KEY, TEST_WORKSPACE);
            traceResourceClient.createTrace(trace2, API_KEY, TEST_WORKSPACE);

            // When - Create dataset items from traces
            var enrichmentOptions = TraceEnrichmentOptions.builder()
                    .includeSpans(false)
                    .includeTags(true)
                    .includeFeedbackScores(false)
                    .includeComments(false)
                    .includeUsage(false)
                    .includeMetadata(false)
                    .build();

            var request = CreateDatasetItemsFromTracesRequest.builder()
                    .traceIds(Set.of(trace1.id(), trace2.id()))
                    .enrichmentOptions(enrichmentOptions)
                    .build();

            datasetResourceClient.createDatasetItemsFromTraces(datasetId, request, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(4); // 2 original + 2 from traces
            assertThat(version2.itemsAdded()).isEqualTo(2); // 2 new items from traces
            // Note: changeDescription is null when adding via traces (not using applyDatasetItemChanges)

            // Verify version 1 is unchanged (immutable)
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(2);

            // Verify latest version has all 4 items
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(latestItems).hasSize(4);

            // Verify the new items have the correct source (at least 2 from traces)
            long traceSourceCount = latestItems.stream()
                    .filter(item -> item.source() == DatasetItemSource.TRACE)
                    .count();
            assertThat(traceSourceCount).isGreaterThanOrEqualTo(2);

            // Verify the trace items have trace IDs set
            var traceItems = latestItems.stream()
                    .filter(item -> item.source() == DatasetItemSource.TRACE)
                    .toList();
            assertThat(traceItems).allMatch(item -> item.traceId() != null);
        }

        @Test
        @DisplayName("Success: Create dataset items from spans creates new version")
        void createFromSpans__whenVersioningEnabled__thenCreateNewVersion() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create some initial items to establish version 1
            createDatasetItems(datasetId, 3);
            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // Tag version 1
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Create traces and spans using proper client helpers
            String projectName = traceIdGenerator.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"prompt\": \"parent trace\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"parent response\"}"))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

            var span1 = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .name("span1")
                    .input(JsonUtils.getJsonNodeFromString("{\"input\": \"span input 1\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"span output 1\"}"))
                    .tags(Set.of("span-tag1"))
                    .build();

            var span2 = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .name("span2")
                    .input(JsonUtils.getJsonNodeFromString("{\"input\": \"span input 2\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"span output 2\"}"))
                    .tags(Set.of("span-tag2"))
                    .build();

            spanResourceClient.createSpan(span1, API_KEY, TEST_WORKSPACE);
            spanResourceClient.createSpan(span2, API_KEY, TEST_WORKSPACE);

            // When - Create dataset items from spans
            var enrichmentOptions = SpanEnrichmentOptions.builder()
                    .includeTags(true)
                    .includeFeedbackScores(false)
                    .includeComments(false)
                    .includeUsage(false)
                    .includeMetadata(false)
                    .build();

            var request = CreateDatasetItemsFromSpansRequest.builder()
                    .spanIds(Set.of(span1.id(), span2.id()))
                    .enrichmentOptions(enrichmentOptions)
                    .build();

            datasetResourceClient.createDatasetItemsFromSpans(datasetId, request, API_KEY, TEST_WORKSPACE);

            // Then - Verify new version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.id()).isNotEqualTo(version1.id());
            assertThat(version2.itemsTotal()).isEqualTo(5); // 3 original + 2 from spans
            assertThat(version2.itemsAdded()).isEqualTo(2); // 2 new items from spans
            // Note: changeDescription is null when adding via spans (not using applyDatasetItemChanges)

            // Verify version 1 is unchanged (immutable)
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(3);

            // Verify latest version has all 5 items
            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(latestItems).hasSize(5);

            // Verify the new items have the correct source and span IDs
            var spanItems = latestItems.stream()
                    .filter(item -> item.source() == DatasetItemSource.SPAN)
                    .toList();
            assertThat(spanItems).hasSize(2);
            assertThat(spanItems).allMatch(item -> item.spanId() != null);
        }

        @Test
        @DisplayName("Success: Create items from traces for TEST_SUITE only includes unwrapped input")
        void createFromTraces__whenTestSuite__thenDataContainsOnlyInput() {
            // Given - Create an TEST_SUITE dataset
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .name(UUID.randomUUID().toString())
                    .type(DatasetType.TEST_SUITE)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // Create a trace with known input
            String projectName = traceIdGenerator.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"topic\": \"Formula1\", \"lang\": \"en\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"F1 is a sport\"}"))
                    .tags(Set.of("trace-tag"))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

            // When - Create dataset items from traces
            var enrichmentOptions = TraceEnrichmentOptions.builder()
                    .includeSpans(false)
                    .includeTags(true)
                    .includeFeedbackScores(false)
                    .includeComments(false)
                    .includeUsage(false)
                    .includeMetadata(false)
                    .build();

            var request = CreateDatasetItemsFromTracesRequest.builder()
                    .traceIds(Set.of(trace.id()))
                    .enrichmentOptions(enrichmentOptions)
                    .build();

            datasetResourceClient.createDatasetItemsFromTraces(datasetId, request, API_KEY, TEST_WORKSPACE);

            // Then - Verify data contains only the unwrapped input fields (not full enriched data)
            var items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(items).hasSize(1);

            var itemData = items.getFirst().data();
            // Should contain only the input fields unwrapped as top-level keys
            assertThat(itemData).containsKey("topic");
            assertThat(itemData).containsKey("lang");
            assertThat(itemData.get("topic").asText()).isEqualTo("Formula1");
            assertThat(itemData.get("lang").asText()).isEqualTo("en");
            // Should NOT contain the enriched keys like "input", "output", "tags", etc.
            assertThat(itemData).doesNotContainKey("input");
            assertThat(itemData).doesNotContainKey("output");
            assertThat(itemData).doesNotContainKey("expected_output");
            assertThat(itemData).doesNotContainKey("tags");
        }

        @Test
        @DisplayName("Success: Create items from spans for TEST_SUITE only includes unwrapped input")
        void createFromSpans__whenTestSuite__thenDataContainsOnlyInput() {
            // Given - Create an TEST_SUITE dataset
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .name(UUID.randomUUID().toString())
                    .type(DatasetType.TEST_SUITE)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // Create a trace and span with known input
            String projectName = traceIdGenerator.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"prompt\": \"parent trace\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"parent response\"}"))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

            var span = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .name("test-span")
                    .input(JsonUtils.getJsonNodeFromString("{\"question\": \"What is F1?\", \"context\": \"sports\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"answer\": \"Formula 1 racing\"}"))
                    .tags(Set.of("span-tag"))
                    .build();

            spanResourceClient.createSpan(span, API_KEY, TEST_WORKSPACE);

            // When - Create dataset items from spans
            var enrichmentOptions = SpanEnrichmentOptions.builder()
                    .includeTags(true)
                    .includeFeedbackScores(false)
                    .includeComments(false)
                    .includeUsage(false)
                    .includeMetadata(false)
                    .build();

            var request = CreateDatasetItemsFromSpansRequest.builder()
                    .spanIds(Set.of(span.id()))
                    .enrichmentOptions(enrichmentOptions)
                    .build();

            datasetResourceClient.createDatasetItemsFromSpans(datasetId, request, API_KEY, TEST_WORKSPACE);

            // Then - Verify data contains only the unwrapped input fields
            var items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(items).hasSize(1);

            var itemData = items.getFirst().data();
            // Should contain only the input fields unwrapped as top-level keys
            assertThat(itemData).containsKey("question");
            assertThat(itemData).containsKey("context");
            assertThat(itemData.get("question").asText()).isEqualTo("What is F1?");
            assertThat(itemData.get("context").asText()).isEqualTo("sports");
            // Should NOT contain the enriched keys
            assertThat(itemData).doesNotContainKey("input");
            assertThat(itemData).doesNotContainKey("output");
            assertThat(itemData).doesNotContainKey("tags");
        }

        @Test
        @DisplayName("Success: Create items from traces for regular DATASET includes all enriched data")
        void createFromTraces__whenRegularDataset__thenDataContainsAllEnrichedFields() {
            // Given - Create a regular DATASET (type must be pinned: PODAM otherwise randomizes it,
            // and a TEST_SUITE unwraps the input instead of keeping the enriched keys)
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .name(UUID.randomUUID().toString())
                    .type(DatasetType.DATASET)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // Create a trace with known input
            String projectName = traceIdGenerator.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .input(JsonUtils.getJsonNodeFromString("{\"topic\": \"Formula1\"}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"response\": \"F1 is a sport\"}"))
                    .tags(Set.of("trace-tag"))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

            // When - Create dataset items from traces
            var enrichmentOptions = TraceEnrichmentOptions.builder()
                    .includeSpans(false)
                    .includeTags(true)
                    .includeFeedbackScores(false)
                    .includeComments(false)
                    .includeUsage(false)
                    .includeMetadata(false)
                    .build();

            var request = CreateDatasetItemsFromTracesRequest.builder()
                    .traceIds(Set.of(trace.id()))
                    .enrichmentOptions(enrichmentOptions)
                    .build();

            datasetResourceClient.createDatasetItemsFromTraces(datasetId, request, API_KEY, TEST_WORKSPACE);

            // Then - Verify data contains the full enriched data (input, output, tags, etc.)
            var items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(items).hasSize(1);

            var itemData = items.getFirst().data();
            // Regular dataset should preserve all enriched fields
            // Note: trace "output" is mapped to "expected_output" during enrichment
            assertThat(itemData).containsKey("input");
            assertThat(itemData).containsKey("expected_output");
            assertThat(itemData).containsKey("tags");
        }
    }

    @Nested
    @DisplayName("Experiment Dataset Version Linking:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ExperimentDatasetVersionLinking {

        private Experiment getExperiment(UUID id) {
            return experimentResourceClient.getExperiment(id, API_KEY, TEST_WORKSPACE);
        }

        @Test
        @DisplayName("Success: Create experiment with explicit dataset version ID")
        void createExperiment_whenExplicitVersionId_thenVersionIdPersisted() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 1);

            var version1 = getLatestVersion(datasetId);

            // when - create experiment with explicit version ID
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version1.id())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // then - experiment should have the specified version ID and version summary
            var createdExperiment = getExperiment(experimentId);
            assertThat(createdExperiment.datasetVersionId()).isEqualTo(version1.id());
            assertThat(createdExperiment.datasetVersionSummary()).isNotNull();
            assertThat(createdExperiment.datasetVersionSummary().id()).isEqualTo(version1.id());
            assertThat(createdExperiment.datasetVersionSummary().versionHash()).isEqualTo(version1.versionHash());
        }

        @Test
        @DisplayName("Success: Create experiment without version ID uses latest version")
        void createExperiment_whenNoVersionId_thenLatestVersionUsed() {
            // given - create dataset with custom fields (not "input"/"output")
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);

            // Create dataset items with custom fields different from trace input/output
            List<DatasetItem> itemsList = List.of(
                    DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .id(null)
                            .source(DatasetItemSource.MANUAL)
                            .traceId(null)
                            .spanId(null)
                            .data(Map.of(
                                    "job_title", JsonUtils.getJsonNodeFromString("\"Software Engineer\""),
                                    "salary", JsonUtils.getJsonNodeFromString("\"100000\"")))
                            .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(itemsList)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // when - create experiment WITHOUT specifying version ID
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // then - experiment should have a version ID and version summary from the dataset
            var createdExperiment = getExperiment(experimentId);
            assertThat(createdExperiment.datasetVersionId()).isNotNull();
            assertThat(createdExperiment.datasetVersionSummary()).isNotNull();
            assertThat(createdExperiment.datasetId()).isEqualTo(datasetId);

            // Verify the version belongs to this dataset
            var allVersions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            var versionIds = allVersions.content().stream().map(DatasetVersion::id).toList();
            assertThat(versionIds).contains(createdExperiment.datasetVersionId());

            // Verify version summary matches the version
            var matchingVersion = allVersions.content().stream()
                    .filter(v -> v.id().equals(createdExperiment.datasetVersionId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(createdExperiment.datasetVersionSummary().id()).isEqualTo(matchingVersion.id());
            assertThat(createdExperiment.datasetVersionSummary().versionHash())
                    .isEqualTo(matchingVersion.versionHash());

            // Now test creating experiment items (this validates the dataset item IDs)
            var datasetItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(datasetItems).hasSize(1);

            var datasetItem = datasetItems.getFirst();

            // Create a trace first (experiment items require a trace ID)
            // The trace's output field should have "input" and "output" keys so they appear in output_keys
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(UUID.randomUUID().toString())
                    .output(JsonUtils.getJsonNodeFromString(
                            "{\"input\": {\"prompt\": \"test prompt\"}, \"output\": {\"response\": \"test response\"}}"))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

            // Create experiment item using the stable dataset item ID
            // Copy input/output from the trace
            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .input(null)
                    .output(trace.output()) // Copy output from trace
                    .usage(null)
                    .feedbackScores(null)
                    .build();

            experimentResourceClient.createExperimentItem(Set.of(experimentItem), API_KEY, TEST_WORKSPACE);

            // Verify experiment item was created successfully
            var experimentItems = experimentResourceClient.getExperimentItems(experiment.name(), API_KEY,
                    TEST_WORKSPACE);
            assertThat(experimentItems).hasSize(1);
            assertThat(experimentItems.getFirst().datasetItemId()).isEqualTo(datasetItem.id());

            // Verify the frontend endpoint returns experiment_items array populated
            var datasetItemsWithExperiments = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), API_KEY, TEST_WORKSPACE);

            assertThat(datasetItemsWithExperiments.content()).hasSize(1);
            var itemWithExperiments = datasetItemsWithExperiments.content().getFirst();

            assertThat(itemWithExperiments.experimentItems())
                    .as("experiment_items array must be populated for frontend to work")
                    .isNotNull()
                    .isNotEmpty()
                    .hasSize(1);

            // Verify the experiment item details are correct
            var returnedExperimentItem = itemWithExperiments.experimentItems().getFirst();
            assertThat(returnedExperimentItem.experimentId()).isEqualTo(experimentId);
            assertThat(returnedExperimentItem.datasetItemId()).isEqualTo(datasetItem.id());

            var columnNames = datasetItemsWithExperiments.columns().stream()
                    .map(Column::name)
                    .collect(Collectors.toSet());
            assertThat(columnNames)
                    .as("Columns should include dataset item data fields (job_title, salary)")
                    .contains("job_title", "salary");
        }

        @Test
        @DisplayName("Success: List experiments returns correct version IDs")
        void listExperiments_whenLinkedToVersion_thenCorrectVersionIdReturned() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 1);

            var version1 = getLatestVersion(datasetId);

            // Create experiment with explicit version
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version1.id())
                    .build();
            experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - list experiments
            var experimentsList = experimentResourceClient.findExperiments(
                    1, 10, datasetId, null, null, null, false, null, null, null, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_OK);

            // then - version ID and version summary should be present in the list
            assertThat(experimentsList.content())
                    .hasSize(1)
                    .first()
                    .satisfies(exp -> {
                        assertThat(exp.datasetVersionId()).isEqualTo(version1.id());
                        assertThat(exp.datasetVersionSummary()).isNotNull();
                        assertThat(exp.datasetVersionSummary().id()).isEqualTo(version1.id());
                        assertThat(exp.datasetVersionSummary().versionHash()).isEqualTo(version1.versionHash());
                    });
        }

        @Test
        @DisplayName("Success: Multiple experiments linked to different versions")
        void listExperiments_whenMultipleVersions_thenCorrectVersionIdsReturned() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 1);

            var version1 = getLatestVersion(datasetId);

            // Create another version
            createDatasetItems(datasetId, 1);
            var version2 = getLatestVersion(datasetId);

            // Create experiment 1 linked to version 1
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version1.id())
                    .build();
            var experimentId1 = experimentResourceClient.create(experiment1, API_KEY, TEST_WORKSPACE);

            // Create experiment 2 linked to version 2
            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version2.id())
                    .build();
            var experimentId2 = experimentResourceClient.create(experiment2, API_KEY, TEST_WORKSPACE);

            // when - list experiments
            var experimentsList = experimentResourceClient.findExperiments(
                    1, 10, datasetId, null, null, null, false, null, null, null, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_OK);

            // then - each experiment should have its correct version ID and version summary
            assertThat(experimentsList.content()).hasSize(2);

            var exp1FromList = experimentsList.content().stream()
                    .filter(e -> e.id().equals(experimentId1))
                    .findFirst()
                    .orElseThrow();
            assertThat(exp1FromList.datasetVersionId()).isEqualTo(version1.id());
            assertThat(exp1FromList.datasetVersionSummary()).isNotNull();
            assertThat(exp1FromList.datasetVersionSummary().id()).isEqualTo(version1.id());
            assertThat(exp1FromList.datasetVersionSummary().versionHash()).isEqualTo(version1.versionHash());

            var exp2FromList = experimentsList.content().stream()
                    .filter(e -> e.id().equals(experimentId2))
                    .findFirst()
                    .orElseThrow();
            assertThat(exp2FromList.datasetVersionId()).isEqualTo(version2.id());
            assertThat(exp2FromList.datasetVersionSummary()).isNotNull();
            assertThat(exp2FromList.datasetVersionSummary().id()).isEqualTo(version2.id());
            assertThat(exp2FromList.datasetVersionSummary().versionHash()).isEqualTo(version2.versionHash());
        }

        @Test
        @DisplayName("Error: Create experiment with non-existent version ID")
        void createExperiment_whenInvalidVersionId_thenConflict() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 1);

            var nonExistentVersionId = ID_GENERATOR.generateId();

            // when - create experiment with non-existent version ID
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(nonExistentVersionId)
                    .build();

            // then - should fail with 409 (aligned with legacy behavior)
            try (var response = experimentResourceClient.callCreate(experiment, API_KEY, TEST_WORKSPACE)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
            }
        }

        @Test
        @DisplayName("Error: Create experiment with version ID from different dataset")
        void createExperiment_whenVersionFromDifferentDataset_thenConflict() {
            // given - create two datasets with versions
            var dataset1Name = UUID.randomUUID().toString();
            var dataset1Id = createDataset(dataset1Name);
            createDatasetItems(dataset1Id, 1);
            var version1 = getLatestVersion(dataset1Id);

            var dataset2Name = UUID.randomUUID().toString();
            createDataset(dataset2Name);

            // when - try to create experiment on dataset2 with version from dataset1
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset2Name)
                    .datasetVersionId(version1.id())
                    .build();

            // then - should fail with 409 (aligned with legacy behavior - version doesn't belong to dataset2)
            try (var response = experimentResourceClient.callCreate(experiment, API_KEY, TEST_WORKSPACE)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
            }
        }

        @Test
        @DisplayName("Success: Pagination count matches filtered results for experiment items")
        void getDatasetItemsWithExperiments_whenFilteredByExperiment_thenCountMatchesFilteredResults() {
            // given - create dataset with 100 items
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 100);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(100);

            // Create two experiments
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version1.id())
                    .build();
            var experimentId1 = experimentResourceClient.create(experiment1, API_KEY, TEST_WORKSPACE);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version1.id())
                    .build();
            var experimentId2 = experimentResourceClient.create(experiment2, API_KEY, TEST_WORKSPACE);

            // Fetch dataset items
            var datasetItems = datasetResourceClient.getDatasetItems(datasetId, 1, 100, null, API_KEY, TEST_WORKSPACE)
                    .content();

            // Link only 10 items to experiment1 (items 0-9) and 5 items to experiment2 (items 10-14)
            linkExperimentItems(experimentId1, datasetItems, 0, 10);
            linkExperimentItems(experimentId2, datasetItems, 10, 15);

            // when - get dataset items filtered by experiment1 (should return 10 items)
            var datasetItemsWithExperiment1 = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId1), API_KEY, TEST_WORKSPACE);

            // then - pagination count should match filtered results (10), not total dataset items (100)
            assertThat(datasetItemsWithExperiment1.total())
                    .as("Total should be 10 (items linked to experiment1), not 100 (all items in dataset)")
                    .isEqualTo(10L);
            assertThat(datasetItemsWithExperiment1.content())
                    .as("Should return all 10 items in one page")
                    .hasSize(10);

            // when - get dataset items filtered by experiment2 (should return 5 items)
            var datasetItemsWithExperiment2 = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId2), API_KEY, TEST_WORKSPACE);

            // then - pagination count should match filtered results (5), not total dataset items (100)
            assertThat(datasetItemsWithExperiment2.total())
                    .as("Total should be 5 (items linked to experiment2), not 100 (all items in dataset)")
                    .isEqualTo(5L);
            assertThat(datasetItemsWithExperiment2.content())
                    .as("Should return all 5 items in one page")
                    .hasSize(5);

            // when - get dataset items filtered by both experiments (should return 15 items total)
            var datasetItemsWithBothExperiments = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId1, experimentId2), API_KEY, TEST_WORKSPACE);

            // then - pagination count should be 15 (combined unique items from both experiments)
            assertThat(datasetItemsWithBothExperiments.total())
                    .as("Total should be 15 (items linked to either experiment), not 100 (all items in dataset)")
                    .isEqualTo(15L);
            // Note: content size will be limited by page size (default 10), but total count should be correct
            assertThat(datasetItemsWithBothExperiments.content().size())
                    .as("Should return items up to page size limit")
                    .isLessThanOrEqualTo(15);
        }

        /**
         * Helper method to link experiment items to dataset items.
         * Creates traces and experiment items for a range of dataset items.
         *
         * @param experimentId The experiment to link items to
         * @param datasetItems The list of dataset items
         * @param startIndex The starting index (inclusive)
         * @param endIndex The ending index (exclusive)
         */
        private void linkExperimentItems(UUID experimentId, List<DatasetItem> datasetItems, int startIndex,
                int endIndex) {
            for (int i = startIndex; i < endIndex; i++) {
                var trace = factory.manufacturePojo(Trace.class).toBuilder()
                        .projectName(UUID.randomUUID().toString())
                        .input(JsonUtils.getJsonNodeFromString("{\"prompt\": \"test prompt\"}"))
                        .output(JsonUtils.getJsonNodeFromString(
                                "{\"input\": {\"prompt\": \"test prompt\"}, \"output\": {\"response\": \"response " + i
                                        + "\"}}"))
                        .build();
                traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

                var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(trace.id())
                        .input(trace.input())
                        .output(trace.output())
                        .usage(null)
                        .feedbackScores(null)
                        .build();

                experimentResourceClient.createExperimentItem(Set.of(experimentItem), API_KEY, TEST_WORKSPACE);
            }
        }

        @Test
        @DisplayName("should sort versioned experiment items by avg(total_estimated_cost) across trials in descending order: OPIK-4611")
        void sortByTotalEstimatedCost__whenDescendingOrder__thenReturnSortedByAverage() {
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 3);

            var version = getLatestVersion(datasetId);
            var datasetItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var projectName = UUID.randomUUID().toString();

            // 6 traces (2 trials per dataset item)
            var traceIds = IntStream.range(0, 6)
                    .mapToObj(i -> {
                        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName).build();
                        traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);
                        return trace.id();
                    })
                    .toList();

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version.id())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // Batch 1 (earlier trials): A=40, B=10, C=30
            var batch1Costs = List.of(
                    java.math.BigDecimal.valueOf(40),
                    java.math.BigDecimal.valueOf(10),
                    java.math.BigDecimal.valueOf(30));
            var batch1Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i))
                            .totalEstimatedCost(batch1Costs.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch1Spans, API_KEY, TEST_WORKSPACE);

            IntStream.range(0, 3).forEach(i -> {
                var item = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(traceIds.get(i))
                        .build();
                experimentResourceClient.createExperimentItem(Set.of(item), API_KEY, TEST_WORKSPACE);
            });

            // Batch 2 (later trials): A=5, B=30, C=2
            // avg: A=(40+5)/2=22.5, B=(10+30)/2=20, C=(30+2)/2=16
            // DESC by avg: A(22.5), B(20), C(16)
            var batch2Costs = List.of(
                    java.math.BigDecimal.valueOf(5),
                    java.math.BigDecimal.valueOf(30),
                    java.math.BigDecimal.valueOf(2));
            var batch2Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i + 3))
                            .totalEstimatedCost(batch2Costs.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch2Spans, API_KEY, TEST_WORKSPACE);

            IntStream.range(0, 3).forEach(i -> {
                var item = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(traceIds.get(i + 3))
                        .build();
                experimentResourceClient.createExperimentItem(Set.of(item), API_KEY, TEST_WORKSPACE);
            });

            var sorting = List.of(new SortingField("total_estimated_cost", Direction.DESC));
            var result = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), null, null, sorting, API_KEY, TEST_WORKSPACE);

            // Verify sorted by avg cost DESC: A(22.5), B(20), C(16)
            assertThat(result.content())
                    .extracting(DatasetItem::id)
                    .containsExactly(
                            datasetItems.get(0).id(),
                            datasetItems.get(1).id(),
                            datasetItems.get(2).id());
        }

        @Test
        @DisplayName("should sort versioned experiment items by avgMap(usage.total_tokens) across trials in ascending order: OPIK-4611")
        void sortByUsageTotalTokens__whenAscendingOrder__thenReturnSortedByAverage() {
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 3);

            var version = getLatestVersion(datasetId);
            var datasetItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var projectName = UUID.randomUUID().toString();

            // 6 traces (2 trials per dataset item)
            var traceIds = IntStream.range(0, 6)
                    .mapToObj(i -> {
                        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName).build();
                        traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);
                        return trace.id();
                    })
                    .toList();

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version.id())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // Batch 1 (earlier trials): A=200, B=40, C=120
            var batch1Usage = List.of(
                    Map.of("total_tokens", 200, "prompt_tokens", 100, "completion_tokens", 100),
                    Map.of("total_tokens", 40, "prompt_tokens", 20, "completion_tokens", 20),
                    Map.of("total_tokens", 120, "prompt_tokens", 60, "completion_tokens", 60));
            var batch1Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i))
                            .usage(batch1Usage.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch1Spans, API_KEY, TEST_WORKSPACE);

            IntStream.range(0, 3).forEach(i -> {
                var item = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(traceIds.get(i))
                        .build();
                experimentResourceClient.createExperimentItem(Set.of(item), API_KEY, TEST_WORKSPACE);
            });

            // Batch 2 (later trials): A=20, B=160, C=10
            // avgMap: A=(200+20)/2=110, B=(40+160)/2=100, C=(120+10)/2=65
            // ASC by avgMap: C(65), B(100), A(110)
            var batch2Usage = List.of(
                    Map.of("total_tokens", 20, "prompt_tokens", 10, "completion_tokens", 10),
                    Map.of("total_tokens", 160, "prompt_tokens", 80, "completion_tokens", 80),
                    Map.of("total_tokens", 10, "prompt_tokens", 5, "completion_tokens", 5));
            var batch2Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i + 3))
                            .usage(batch2Usage.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch2Spans, API_KEY, TEST_WORKSPACE);

            IntStream.range(0, 3).forEach(i -> {
                var item = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(traceIds.get(i + 3))
                        .build();
                experimentResourceClient.createExperimentItem(Set.of(item), API_KEY, TEST_WORKSPACE);
            });

            var sorting = List.of(new SortingField("usage.total_tokens", Direction.ASC));
            var result = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), null, null, sorting, API_KEY, TEST_WORKSPACE);

            // Verify sorted by avg usage ASC: C(65), B(100), A(110)
            assertThat(result.content())
                    .extracting(DatasetItem::id)
                    .containsExactly(
                            datasetItems.get(2).id(),
                            datasetItems.get(1).id(),
                            datasetItems.get(0).id());
        }

        static Stream<Arguments> sortByJsonKeyThroughPushTopLimit() {
            // namespace, JSON key (with special characters), direction, expected item-index order
            return Stream.of(
                    Arguments.of("output", "score's", Direction.ASC, List.of(0, 1, 2)),
                    Arguments.of("output", "score's", Direction.DESC, List.of(2, 1, 0)),
                    Arguments.of("input", "in\"put", Direction.ASC, List.of(0, 1, 2)),
                    Arguments.of("input", "in\"put", Direction.DESC, List.of(2, 1, 0)),
                    Arguments.of("metadata", "me\\ta", Direction.ASC, List.of(0, 1, 2)),
                    Arguments.of("metadata", "me\\ta", Direction.DESC, List.of(2, 1, 0)));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("should sort versioned experiment items by a JSON key (output/input/metadata) through the push-top-limit path")
        void sortByJsonKeyThroughPushTopLimit(String namespace, String jsonKey, Direction direction,
                List<Integer> expectedIndexOrder) {
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            int count = 3;
            createDatasetItems(datasetId, count);

            var version = getLatestVersion(datasetId);
            var datasetItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

            var projectName = UUID.randomUUID().toString();

            // One trial per dataset item; each trace carries a distinct value under the requested key (which
            // contains special characters) in the requested namespace. Sorting by <namespace>.<key> routes
            // through the push-top-limit path, whose JSON expression binds the key as a parameter
            // (JSONExtractRaw(argMax(...), :param)).
            var traceIds = IntStream.range(0, count)
                    .mapToObj(i -> {
                        var value = JsonUtils.valueToTree(Map.of(jsonKey, (i + 1) * 10));
                        var builder = factory.manufacturePojo(Trace.class).toBuilder().projectName(projectName);
                        switch (namespace) {
                            case "output" -> builder.output(value);
                            case "input" -> builder.input(value);
                            case "metadata" -> builder.metadata(value);
                            default -> throw new IllegalStateException("Unexpected namespace: " + namespace);
                        }
                        var trace = builder.build();
                        traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);
                        return trace.id();
                    })
                    .toList();

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(datasetName)
                    .datasetVersionId(version.id())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            IntStream.range(0, count).forEach(i -> {
                var item = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experimentId)
                        .datasetItemId(datasetItems.get(i).id())
                        .traceId(traceIds.get(i))
                        .build();
                experimentResourceClient.createExperimentItem(Set.of(item), API_KEY, TEST_WORKSPACE);
            });

            // Materialize experiment_item_aggregates so the query takes the push-top-limit branch
            // (applyPushTopLimit requires hasAggregated && !hasRaw); otherwise it falls back to the raw
            // path with an ordinary OFFSET and the push-top-limit CTE would go untested.
            experimentAggregatesService.populateAggregations(experimentId)
                    .contextWrite(ctx -> ctx
                            .put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, WORKSPACE_ID))
                    .block();

            // Baseline fetch (no sorting) captures the full objects as returned; the assertion only tests order.
            var baseline = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), null, null, null, API_KEY, TEST_WORKSPACE).content();
            assertThat(baseline).hasSize(count);

            Map<UUID, DatasetItem> baselineById = baseline.stream()
                    .collect(Collectors.toMap(DatasetItem::id, item -> item));
            List<DatasetItem> expected = expectedIndexOrder.stream()
                    .map(i -> baselineById.get(datasetItems.get(i).id()))
                    .toList();

            var sorting = List.of(SortingField.builder().field(namespace + "." + jsonKey).direction(direction).build());
            var sorted = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), null, null, sorting, API_KEY, TEST_WORKSPACE);

            // Compare the whole DatasetItem objects, in order - not just their ids.
            assertDatasetItemsInOrder(sorted.content(), expected);

            // Page boundary: with size=2, page 2 returns only the trailing item in sort order, exercising the
            // push-top-limit OFFSET :top_offset + outer LIMIT path; total stays at the full matching count.
            var pageTwo = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), null, null, sorting, 2, 2, API_KEY, TEST_WORKSPACE);
            assertThat(pageTwo.total()).isEqualTo(count);
            assertDatasetItemsInOrder(pageTwo.content(), List.of(expected.get(count - 1)));
        }

        @Test
        @DisplayName("Success: PUT /items without query param returns 204 (backward compatibility)")
        void putItems_whenRespondWithLatestVersionNotSet_thenReturnsNoContent() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);

            var items = IntStream.range(0, 2)
                    .mapToObj(i -> {
                        DatasetItem item = DatasetResourceClient.buildDatasetItem(factory);
                        Map<String, JsonNode> data = Map.of(
                                "input", JsonUtils.getJsonNodeFromString("\"test input " + i + "\""),
                                "output", JsonUtils.getJsonNodeFromString("\"test output " + i + "\""));
                        return item.toBuilder()
                                .id(null)
                                .source(DatasetItemSource.MANUAL)
                                .traceId(null)
                                .spanId(null)
                                .data(data)
                                .build();
                    })
                    .toList();

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();

            // when - PUT without query param (default behavior)
            try (var actualResponse = datasetResourceClient.callCreateDatasetItems(batch, TEST_WORKSPACE, API_KEY)) {
                // then - should return 204 No Content (backward compatible)
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }
        }
    }

    @Nested
    @DisplayName("Stream Dataset Items With Versioning:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class StreamDatasetItemsWithVersioning {

        @Test
        @DisplayName("Success: Stream items uses latest version when toggle is ON")
        void streamItems_whenVersioningEnabled_thenUsesLatestVersion() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);

            // Create initial version with 2 items
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);

            // Create second version with 1 more item (total 3)
            createDatasetItems(datasetId, 1);
            var version2 = getLatestVersion(datasetId);

            assertThat(version1.id()).isNotEqualTo(version2.id());
            assertThat(version2.itemsTotal()).isEqualTo(3);

            // when - stream items without specifying version
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(datasetName)
                    .steamLimit(100)
                    .build();
            var streamedItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY, TEST_WORKSPACE);

            // then - should get items from latest version (3 items)
            assertThat(streamedItems).hasSize(3);
        }

        @Test
        @DisplayName("Success: Stream items with explicit version parameter")
        void streamItems_whenVersionSpecified_thenUsesSpecifiedVersion() {
            // given
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);

            // Create version 1 with 2 items
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Create version 2 with 1 more item (total 3)
            createDatasetItems(datasetId, 1);
            var version2 = getLatestVersion(datasetId);

            assertThat(version1.id()).isNotEqualTo(version2.id());
            assertThat(version2.itemsTotal()).isEqualTo(3);

            // when - stream items from version 1 using tag
            var streamRequestV1 = DatasetItemStreamRequest.builder()
                    .datasetName(datasetName)
                    .steamLimit(100)
                    .datasetVersion("v1")
                    .build();
            var streamedItemsV1 = datasetResourceClient.streamDatasetItems(streamRequestV1, API_KEY, TEST_WORKSPACE);

            // then - should get 2 items from version 1
            assertThat(streamedItemsV1).hasSize(2);

            // when - stream items from version 2 using 'latest' tag
            var streamRequestV2 = DatasetItemStreamRequest.builder()
                    .datasetName(datasetName)
                    .steamLimit(100)
                    .datasetVersion(DatasetVersionService.LATEST_TAG)
                    .build();
            var streamedItemsV2 = datasetResourceClient.streamDatasetItems(streamRequestV2, API_KEY, TEST_WORKSPACE);

            // then - should get 3 items from version 2
            assertThat(streamedItemsV2).hasSize(3);
        }
    }

    @Nested
    @DisplayName("Delete Versioned Dataset:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteVersionedDataset {

        @Test
        @DisplayName("Success: Delete dataset with versions and tags")
        void deleteDataset__whenVersionedDatasetWithTags__thenReturnNoContent() {
            // given - create a dataset with versions and tags
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);

            // Create version 1 with items
            createDatasetItems(datasetId, 2);
            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            // Create version 2 with more items
            createDatasetItems(datasetId, 1);
            var version2 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version2.versionHash(),
                    DatasetVersionTag.builder().tag("production").build(), API_KEY, TEST_WORKSPACE);

            // Verify dataset and versions exist
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE, 1, 10);
            assertThat(versions.content()).hasSize(2);

            // when - delete the dataset
            try (var actualResponse = datasetResourceClient.callDeleteDataset(datasetId, API_KEY, TEST_WORKSPACE)) {
                // then - should return 204 No Content
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            // Verify dataset is deleted
            try (var getResponse = datasetResourceClient.callGetDatasetById(datasetId, API_KEY, TEST_WORKSPACE)) {
                assertThat(getResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            }
        }
    }

    @Nested
    @DisplayName("Batch Versioning with batch_group_id:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class BatchVersioningTests {

        @Test
        @DisplayName("Success: Duplicate stable id in the version-creating batch counts once (OPIK-7891)")
        void putItems__whenCreatingBatchRepeatsStableId__thenCountedOnce() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            // The SDK's parallel upload sends every batch under one batch_group_id. The batch that
            // arrives first CREATES the version, and that path derives itemsTotal from insertItems.
            // That used to return items.size() -- the raw list length, deliberately not a DB row count
            // (ClickHouse async inserts report 0 before commit) -- so a stable id repeated inside the
            // first batch was counted twice while ClickHouse collapsed it to one row. It now counts
            // distinct dataset_item_ids, which is what this test pins.
            var duplicatedId = TestIdGeneratorFactory.create().generateId();
            var distinctId = TestIdGeneratorFactory.create().generateId();

            var distinctItem = DatasetItem.builder()
                    .id(distinctId)
                    .datasetItemId(distinctId)
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"third\"")))
                    .build();

            var items = List.of(
                    DatasetItem.builder()
                            .id(duplicatedId)
                            .source(DatasetItemSource.SDK)
                            .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"first\"")))
                            .build(),
                    DatasetItem.builder()
                            .id(duplicatedId)
                            .source(DatasetItemSource.SDK)
                            .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"second\"")))
                            .build(),
                    distinctItem);

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .batchGroupId(UUID.randomUUID())
                    .items(items)
                    .build(), TEST_WORKSPACE, API_KEY);

            var version = getLatestVersion(datasetId);
            var stored = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 100, version.versionHash(), API_KEY, TEST_WORKSPACE).content();

            // Which revision of the repeated id survives is deliberately NOT asserted: every row in a
            // batch is written with the same now64(9), and the read dedupes with
            // `ORDER BY dataset_item_id DESC, last_updated_at DESC LIMIT 1 BY dataset_item_id` -- no
            // tie-breaker, so either payload may win. Pinning "second" would be asserting an accident.
            // What is guaranteed, and what the fix is about: exactly one row per distinct id, and a
            // counter that agrees with it.
            assertThat(stored).extracting(DatasetItem::id)
                    .containsExactlyInAnyOrder(duplicatedId, distinctId);
            var storedDistinctItems = stored.stream().filter(item -> distinctId.equals(item.id())).toList();
            assertThat(storedDistinctItems).hasSize(1);
            assertDatasetItem(storedDistinctItems.getFirst(), distinctItem);

            // items_total must agree with what is actually stored.
            assertThat(version.itemsTotal()).isEqualTo(stored.size());
        }

        @Test
        @DisplayName("Success: Duplicate stable id across batches in one group counts once (OPIK-7891)")
        void putItems__whenDuplicateStableIdSpansBatchesInGroup__thenCountedOnce() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            var batchGroupId = UUID.randomUUID();

            // Mirrors the SDK's parallel upload: several batches under one batch_group_id fold into
            // one version. The first batch creates it, later batches append. A stable id present in
            // both must contribute exactly one item to the total.
            var sharedId = TestIdGeneratorFactory.create().generateId();
            var otherId = TestIdGeneratorFactory.create().generateId();

            var otherItem = DatasetItem.builder()
                    .id(otherId)
                    .datasetItemId(otherId)
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"other\"")))
                    .build();

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .batchGroupId(batchGroupId)
                    .items(List.of(
                            DatasetItem.builder()
                                    .id(sharedId)
                                    .source(DatasetItemSource.SDK)
                                    .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"first\"")))
                                    .build(),
                            otherItem))
                    .build(), TEST_WORKSPACE, API_KEY);

            // The second batch re-sends the shared id with new content, so it is an update:
            // one row, holding the later revision.
            var updatedShared = DatasetItem.builder()
                    .id(sharedId)
                    .datasetItemId(sharedId)
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("value", JsonUtils.getJsonNodeFromString("\"updated\"")))
                    .build();

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .batchGroupId(batchGroupId)
                    .items(List.of(updatedShared))
                    .build(), TEST_WORKSPACE, API_KEY);

            var version = getLatestVersion(datasetId);
            var stored = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 100, version.versionHash(), API_KEY, TEST_WORKSPACE).content();

            assertDatasetItemsInAnyOrder(stored, updatedShared, otherItem);
            assertThat(version.itemsTotal()).isEqualTo(stored.size());
        }

        @Test
        @DisplayName("Success: Multiple INSERT batches with same batch_group_id create single version")
        void putItems_whenSameBatchId_thenSingleVersion() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());
            var batchGroupId = UUID.randomUUID();

            // When - Send 3 batches with same batch_group_id
            var batch1Items = generateDatasetItems(2);
            var batch1 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(batch1Items)
                    .batchGroupId(batchGroupId)
                    .build();

            datasetResourceClient.createDatasetItems(batch1, TEST_WORKSPACE, API_KEY);

            var batch2Items = generateDatasetItems(3);
            var batch2 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(batch2Items)
                    .batchGroupId(batchGroupId)
                    .build();

            datasetResourceClient.createDatasetItems(batch2, TEST_WORKSPACE, API_KEY);

            var batch3Items = generateDatasetItems(1);
            var batch3 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(batch3Items)
                    .batchGroupId(batchGroupId)
                    .build();

            datasetResourceClient.createDatasetItems(batch3, TEST_WORKSPACE, API_KEY);

            // Then - Verify only ONE version was created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            // Verify the version has all 6 items (2 + 3 + 1)
            var version = getLatestVersion(datasetId);
            assertThat(version.itemsTotal()).isEqualTo(6);
            assertThat(version.itemsAdded()).isEqualTo(6);
            // Appends of brand-new items move total and added only; nothing here is an update or a delete.
            assertThat(version.itemsModified()).isZero();
            assertThat(version.itemsDeleted()).isZero();
            assertThat(version.versionName()).isEqualTo("v1");

            // Verify items can be fetched
            var items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE);
            assertThat(items.content()).hasSize(6);
        }

        @Test
        @DisplayName("Success: Different batch_group_ids create different versions")
        void putItems_whenDifferentBatchIds_thenMultipleVersions() {
            // Given - Create dataset
            var datasetId = createDataset(UUID.randomUUID().toString());
            var batchGroupId1 = UUID.randomUUID();
            var batchGroupId2 = UUID.randomUUID();

            // When - Send batch with batchGroupId1
            var batch1Items = generateDatasetItems(2);
            var batch1 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(batch1Items)
                    .batchGroupId(batchGroupId1)
                    .build();

            datasetResourceClient.createDatasetItems(batch1, TEST_WORKSPACE, API_KEY);

            // When - Send batch with batchGroupId2
            var batch2Items = generateDatasetItems(3);
            var batch2 = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(batch2Items)
                    .batchGroupId(batchGroupId2)
                    .build();

            datasetResourceClient.createDatasetItems(batch2, TEST_WORKSPACE, API_KEY);

            // Then - Verify TWO versions were created
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            // Verify version 1 has 2 items
            var version1 = versions.content().getLast(); // Oldest first
            assertThat(version1.itemsTotal()).isEqualTo(2);
            assertThat(version1.versionName()).isEqualTo("v1");

            // Verify version 2 has 5 items (2 from v1 + 3 new)
            var version2 = versions.content().getFirst(); // Latest first
            assertThat(version2.itemsTotal()).isEqualTo(5);
            assertThat(version2.versionName()).isEqualTo("v2");
        }
    }

    @Nested
    @DisplayName("Batch Versioning - DELETE Operations")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class BatchVersioningDeleteTests {

        @Test
        @DisplayName("Success: Same batch_group_id for multiple DELETE batches creates single version")
        void deleteItems_whenSameBatchGroupId_thenSingleVersion() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = generateDatasetItems(10);
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get the version to retrieve item IDs
            var version1 = getLatestVersion(datasetId);
            var itemsPage = datasetResourceClient.getDatasetItems(datasetId, 1, 20, version1.versionHash(), API_KEY,
                    TEST_WORKSPACE);
            var itemIds = itemsPage.content().stream()
                    .map(DatasetItem::datasetItemId)
                    .toList();

            var batchGroupId = UUID.randomUUID();

            // When - Delete items in multiple batches with same batch_group_id
            // First batch: delete 3 items (itemIds is mutually exclusive with datasetId)
            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(0, 3)))
                    .batchGroupId(batchGroupId)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            // Second batch: delete 2 more items
            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(3, 5)))
                    .batchGroupId(batchGroupId)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Then - Verify only TWO versions exist (v1 = initial insert, v2 = all deletions)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            // Verify v1 has 10 items
            var versionAfter1 = versions.content().getLast(); // Oldest first
            assertThat(versionAfter1.itemsTotal()).isEqualTo(10);
            assertThat(versionAfter1.versionName()).isEqualTo("v1");

            // Verify v2 has 5 items (10 - 5 deleted)
            var version2 = versions.content().getFirst(); // Latest first
            assertThat(version2.itemsTotal()).isEqualTo(5);
            assertThat(version2.itemsDeleted()).isEqualTo(5);
            assertThat(version2.versionName()).isEqualTo("v2");
        }

        @Test
        @DisplayName("Success: Different batch_group_ids for DELETE create different versions")
        void deleteItems_whenDifferentBatchGroupIds_thenMultipleVersions() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = generateDatasetItems(10);
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get the version to retrieve item IDs
            var version1 = getLatestVersion(datasetId);
            var itemsPage = datasetResourceClient.getDatasetItems(datasetId, 1, 20, version1.versionHash(), API_KEY,
                    TEST_WORKSPACE);
            var itemIds = itemsPage.content().stream()
                    .map(DatasetItem::datasetItemId)
                    .toList();

            var batchGroupId1 = UUID.randomUUID();
            var batchGroupId2 = UUID.randomUUID();

            // When - Delete with first batch_group_id (itemIds is mutually exclusive with datasetId)
            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(0, 3)))
                    .batchGroupId(batchGroupId1)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            // When - Delete with second batch_group_id
            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(3, 5)))
                    .batchGroupId(batchGroupId2)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Then - Verify THREE versions exist (v1 = insert, v2 = first delete, v3 = second delete)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(3);

            // Verify v1 has 10 items
            var versionAfter1 = versions.content().get(2); // Oldest
            assertThat(versionAfter1.itemsTotal()).isEqualTo(10);
            assertThat(versionAfter1.versionName()).isEqualTo("v1");

            // Verify v2 has 7 items (10 - 3)
            var version2 = versions.content().get(1);
            assertThat(version2.itemsTotal()).isEqualTo(7);
            assertThat(version2.itemsDeleted()).isEqualTo(3);
            assertThat(version2.versionName()).isEqualTo("v2");

            // Verify v3 has 5 items (7 - 2)
            var version3 = versions.content().getFirst(); // Latest
            assertThat(version3.itemsTotal()).isEqualTo(5);
            assertThat(version3.itemsDeleted()).isEqualTo(2);
            assertThat(version3.versionName()).isEqualTo("v3");
        }

        @Test
        @DisplayName("Success: Old SDK without batch_group_id creates version per delete")
        void deleteItems_whenNoBatchGroupId_thenVersionPerDelete() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = generateDatasetItems(10);
            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get the version to retrieve item IDs
            var version1 = getLatestVersion(datasetId);
            var itemsPage = datasetResourceClient.getDatasetItems(datasetId, 1, 20, version1.versionHash(), API_KEY,
                    TEST_WORKSPACE);
            var itemIds = itemsPage.content().stream()
                    .map(DatasetItem::datasetItemId)
                    .toList();

            // When - Delete items in multiple batches WITHOUT batch_group_id (old SDK)
            // itemIds is mutually exclusive with datasetId
            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(0, 3)))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(Set.copyOf(itemIds.subList(3, 5)))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Then - Verify THREE versions (v1 = insert, v2 = first delete, v3 = second delete)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(3);

            // Each delete should create its own version
            var version2 = versions.content().get(1);
            assertThat(version2.itemsTotal()).isEqualTo(7);
            assertThat(version2.itemsDeleted()).isEqualTo(3);

            var version3 = versions.content().get(0);
            assertThat(version3.itemsTotal()).isEqualTo(5);
            assertThat(version3.itemsDeleted()).isEqualTo(2);
        }

        @Test
        @DisplayName("Success: Filter-based deletion without batch_group_id mutates latest version")
        void deleteItems_whenFilterBasedDeletionWithoutBatchGroupId_thenMutatesLatestVersion() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = List.of(
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test1\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output1\"")))
                            .build(),
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test2\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output2\"")))
                            .build(),
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test3\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output3\"")))
                            .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get the initial version
            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // When - Delete items using filter WITHOUT batch_group_id (should mutate in-place)
            var filter = DatasetItemFilter.builder()
                    .field(DatasetItemField.DATA)
                    .key("input")
                    .operator(Operator.CONTAINS)
                    .value("test1")
                    .build();

            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .batchGroupId(null) // No batch_group_id = mutate in-place
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - Verify STILL ONE version (mutated in-place)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            // Version should have updated counts
            var updatedVersion = versions.content().get(0);
            assertThat(updatedVersion.id()).isEqualTo(version1.id()); // Same version ID
            assertThat(updatedVersion.itemsTotal()).isEqualTo(2); // 3 - 1 deleted
            assertThat(updatedVersion.itemsDeleted()).isEqualTo(1);

            // Verify the correct item was deleted
            var itemsPage = datasetResourceClient.getDatasetItems(datasetId, 1, 20, updatedVersion.versionHash(),
                    API_KEY, TEST_WORKSPACE);
            assertThat(itemsPage.content()).hasSize(2);
            assertThat(itemsPage.content())
                    .extracting(item -> item.data().get("input").asText())
                    .containsExactlyInAnyOrder("test2", "test3");
        }

        @Test
        @DisplayName("Success: Empty filter list (delete all) without batch_group_id mutates latest version")
        void deleteItems_whenEmptyFilterListWithoutBatchGroupId_thenDeletesAllAndMutatesLatestVersion() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            var items = List.of(
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test1\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output1\"")))
                            .build(),
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test2\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output2\"")))
                            .build(),
                    DatasetItem.builder()
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test3\""),
                                    "expected", JsonUtils.getJsonNodeFromString("\"output3\"")))
                            .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Get the initial version
            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(3);

            // When - Delete all items using empty filter list WITHOUT batch_group_id (should mutate in-place)
            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of()) // Empty filters = delete all
                    .batchGroupId(null) // No batch_group_id = mutate in-place
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - Verify STILL ONE version (mutated in-place)
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(1);

            // Version should have all items deleted
            var updatedVersion = versions.content().get(0);
            assertThat(updatedVersion.id()).isEqualTo(version1.id()); // Same version ID
            assertThat(updatedVersion.itemsTotal()).isEqualTo(0); // All items deleted
            assertThat(updatedVersion.itemsDeleted()).isEqualTo(3);

            // Verify no items remain
            var itemsPage = datasetResourceClient.getDatasetItems(datasetId, 1, 20, updatedVersion.versionHash(),
                    API_KEY, TEST_WORKSPACE);
            assertThat(itemsPage.content()).isEmpty();
        }

        @Test
        @DisplayName("Bug OPIK-3894: Batched deletion with same batch_group_id should append to same version")
        void deleteItems_whenBatchedDeletionWithSameBatchGroupId_thenAppendsToSameVersion() {
            // Given - Create dataset with 20 items (simulating larger dataset)
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 20);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(20);

            // Get items from version 1
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 30, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(20);

            // Simulate SDK batching: SDK breaks 10-item deletion into 2 batches with same batch_group_id
            var batchGroupId = UUID.randomUUID();

            // When - Batch 1: Delete first 5 items with batch_group_id
            var batch1Ids = v1Items.subList(0, 5).stream()
                    .map(DatasetItem::id)
                    .collect(Collectors.toSet());

            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(batch1Ids)
                    .batchGroupId(batchGroupId) // Same batch_group_id for all batches
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            // Then - Version 2 created with 5 items deleted
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versions.content()).hasSize(2);

            var version2AfterBatch1 = getLatestVersion(datasetId);
            assertThat(version2AfterBatch1.itemsTotal()).isEqualTo(15); // 20 - 5 = 15
            assertThat(version2AfterBatch1.itemsDeleted()).isEqualTo(5);

            // When - Batch 2: Delete next 5 items with SAME batch_group_id
            var batch2Ids = v1Items.subList(5, 10).stream()
                    .map(DatasetItem::id)
                    .collect(Collectors.toSet());

            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(batch2Ids)
                    .batchGroupId(batchGroupId) // SAME batch_group_id - should append to version 2
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Then - STILL only 2 versions (batch 2 appended to version 2, not created version 3)
            var versionsAfterBatch2 = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterBatch2.content())
                    .as("Should still have 2 versions - batch 2 appends to version 2")
                    .hasSize(2);

            // Version 2 should now have 10 items deleted total (5 from batch 1 + 5 from batch 2)
            var version2AfterBatch2 = getLatestVersion(datasetId);
            assertThat(version2AfterBatch2.id())
                    .as("Should be the same version ID")
                    .isEqualTo(version2AfterBatch1.id());
            assertThat(version2AfterBatch2.itemsTotal())
                    .as("Should have 10 items remaining (20 - 10 deleted)")
                    .isEqualTo(10);
            assertThat(version2AfterBatch2.itemsDeleted())
                    .as("Should show 10 total items deleted")
                    .isEqualTo(10);

            // Verify the actual items in version 2
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 30, version2AfterBatch2.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(10);
        }

        @Test
        @DisplayName("Deletion correctly filters out non-existent IDs during row ID mapping")
        void deleteItems_whenFirstItemDoesNotExist_thenFiltersNonExistentAndDeletesValid() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 10);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(10);

            // Get items from version 1
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 20, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(10);

            // When - Try to delete items where the FIRST ID is non-existent, but the rest are valid
            var nonExistentId = UUID.randomUUID(); // Completely made-up ID that doesn't exist
            var validIds = v1Items.subList(0, 5).stream()
                    .map(DatasetItem::datasetItemId) // Use stable dataset_item_id (SDK path)
                    .collect(Collectors.toSet());

            // Create a list where non-existent ID is FIRST (order matters!)
            var idsWithNonExistentFirst = new java.util.LinkedHashSet<UUID>();
            idsWithNonExistentFirst.add(nonExistentId); // NON-EXISTENT ID FIRST
            idsWithNonExistentFirst.addAll(validIds); // Valid IDs after

            var batchGroupId = UUID.randomUUID();
            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(idsWithNonExistentFirst)
                    .batchGroupId(batchGroupId)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - System correctly handles non-existent first ID by filtering it during mapping
            var versionsAfter = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfter.content())
                    .as("Version 2 should be created with 5 valid items deleted")
                    .hasSize(2);

            // Version 2 was created with 5 items deleted (non-existent ID was filtered out)
            var version2 = getLatestVersion(datasetId);
            assertThat(version2.itemsTotal()).isEqualTo(5); // 10 - 5 = 5 items remaining
            assertThat(version2.itemsDeleted()).isEqualTo(5); // 5 valid items deleted
        }

        @Test
        @DisplayName("Bug OPIK-3894 FIX: When some IDs are non-existent, resolve dataset from any existing ID")
        void deleteItems_whenSomeIdsAreNonExistentDatasetItemIds_thenResolvesFromExistingIds() {
            // Given - Create dataset with items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 10);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(10);

            // Get items from version 1
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 20, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(10);

            // When - Delete with mix: non-existent IDs FIRST, then valid IDs
            // Before fix: would fail because first ID doesn't resolve to a dataset
            // After fix: should try all IDs until one resolves successfully
            var nonExistentIds = Set.of(UUID.randomUUID(), UUID.randomUUID());
            var validIds = v1Items.subList(0, 5).stream()
                    .map(DatasetItem::datasetItemId)
                    .collect(Collectors.toSet());

            var mixedIds = new java.util.LinkedHashSet<UUID>();
            mixedIds.addAll(nonExistentIds); // Non-existent first
            mixedIds.addAll(validIds); // Valid after

            var batchGroupId = UUID.randomUUID();
            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(mixedIds)
                    .batchGroupId(batchGroupId)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest, TEST_WORKSPACE, API_KEY);

            // Then - FIX: Version 2 should be created with 5 items deleted
            var versionsAfter = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfter.content())
                    .as("FIX: Should create version 2 by resolving dataset from valid IDs")
                    .hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.itemsTotal()).isEqualTo(5); // 10 - 5 = 5
            assertThat(version2.itemsDeleted()).isEqualTo(5);
        }

        @Test
        @DisplayName("Bug OPIK-3894: After first batch deletes items, second batch with same batch_group_id but deleted IDs fails")
        void deleteItems_whenSecondBatchContainsAlreadyDeletedIds_thenSecondBatchFails() {
            // Given - Create dataset with 20 items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 20);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(20);

            // Get items from version 1 - save their stable dataset_item_ids
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 30, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(20);

            var allItemIds = v1Items.stream()
                    .map(DatasetItem::datasetItemId)
                    .collect(Collectors.toList());

            // Simulate SDK batching: same batch_group_id for related batches
            var batchGroupId = UUID.randomUUID();

            // When - Batch 1: Delete first 10 items (simulating partial deletion of 2500 items)
            var batch1Ids = new HashSet<>(allItemIds.subList(0, 10));
            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(batch1Ids)
                    .batchGroupId(batchGroupId)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            // Version 2 created with 10 items deleted
            var version2 = getLatestVersion(datasetId);
            assertThat(version2.itemsTotal()).isEqualTo(10);
            assertThat(version2.itemsDeleted()).isEqualTo(10);

            // When - Batch 2: SDK retries with SAME IDs (already deleted) + new IDs
            // This simulates SDK bug where it resends some already-deleted IDs
            var batch2Ids = new java.util.HashSet<UUID>();
            batch2Ids.addAll(allItemIds.subList(5, 10)); // 5 already deleted
            batch2Ids.addAll(allItemIds.subList(10, 15)); // 5 new items to delete

            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(batch2Ids) // Mix of deleted + valid IDs
                    .batchGroupId(batchGroupId) // SAME batch_group_id
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Then - Version 2 should be updated with 5 more items deleted (the valid ones)
            var version2Updated = getLatestVersion(datasetId);
            assertThat(version2Updated.id()).isEqualTo(version2.id()); // Same version
            assertThat(version2Updated.itemsTotal())
                    .as("Should have 5 items remaining (20 - 10 - 5)")
                    .isEqualTo(5);
            assertThat(version2Updated.itemsDeleted())
                    .as("Should show 15 total items deleted (10 + 5)")
                    .isEqualTo(15);

            // Verify actual items
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 30, version2Updated.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(5);
        }

        @Test
        @DisplayName("Bug OPIK-3894: Complete ticket reproduction - old SDK update, new SDK insert, batched delete")
        void deleteItems_whenCompleteTicketScenario_thenAllOperationsSucceed() {
            // STEP 1: Create dataset with initial items
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 100);

            var version1 = getLatestVersion(datasetId);
            assertThat(version1.itemsTotal()).isEqualTo(100);

            // STEP 2: Update via OLD SDK (<0.83) - no batch_group_id, mutates latest version
            // Use helper method without batch_group_id to simulate old SDK
            createDatasetItemsWithoutBatchGroupId(datasetId, 1);

            // Verify STILL version 1 (mutated in-place)
            var versionsAfterUpdate = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterUpdate.content()).hasSize(1);
            assertThat(versionsAfterUpdate.content().get(0).itemsTotal()).isEqualTo(101);

            // STEP 3: Insert 150 items with NEW SDK (with batch_group_id) - creates version 2
            createDatasetItems(datasetId, 150);

            var versionsAfterInsert = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterInsert.content()).hasSize(2);

            var version2 = getLatestVersion(datasetId);
            assertThat(version2.itemsTotal()).isEqualTo(251); // 101 + 150

            // STEP 4: Delete 300 items with NEW SDK in batches (SDK sends row IDs)
            // Note: We only have 251 items, so SDK will send all 251 row IDs in batches
            var allItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 300, version2.versionHash(), API_KEY, TEST_WORKSPACE).content();

            var allRowIds = allItems.stream()
                    .map(DatasetItem::id) // SDK sends row IDs, not dataset_item_ids
                    .collect(Collectors.toList());

            // batches: 100, 151 (non-overlapping batches with same batch_group_id)
            var batchGroupId2 = UUID.randomUUID();

            // Batch 1: First 1000 items
            var batch1Ids = new HashSet<>(allRowIds.subList(0, 100));
            var deleteRequest1 = DatasetItemsDelete.builder()
                    .itemIds(batch1Ids)
                    .batchGroupId(batchGroupId2)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest1, TEST_WORKSPACE, API_KEY);

            // Verify version 3 created
            var versionsAfterBatch1 = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterBatch1.content()).hasSize(3);

            var version3 = getLatestVersion(datasetId);
            assertThat(version3.itemsDeleted()).isEqualTo(100);
            assertThat(version3.itemsTotal()).isEqualTo(151);

            // Batch 2: Remaining 151 items (SAME batch_group_id - should append to version 3)
            var batch2Ids = new HashSet<>(allRowIds.subList(100, allRowIds.size()));
            var deleteRequest2 = DatasetItemsDelete.builder()
                    .itemIds(batch2Ids)
                    .batchGroupId(batchGroupId2)
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest2, TEST_WORKSPACE, API_KEY);

            // Verify STILL version 3 (appended)
            var versionsAfterBatch2 = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterBatch2.content()).hasSize(3);

            var version3Updated = getLatestVersion(datasetId);
            assertThat(version3Updated.id()).isEqualTo(version3.id());
            assertThat(version3Updated.itemsDeleted()).isEqualTo(251);
            assertThat(version3Updated.itemsTotal()).isEqualTo(0);

            // STEP 5: Try another deletion with new batch_group_id (no items left)
            var deleteRequest3 = DatasetItemsDelete.builder()
                    .itemIds(Set.of(UUID.randomUUID(), UUID.randomUUID()))
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.deleteDatasetItems(deleteRequest3, TEST_WORKSPACE, API_KEY);

            // Should not create new version (no items to delete)
            var versionsAfterDelete3 = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            assertThat(versionsAfterDelete3.content()).hasSize(3);

            // STEP 6: Try dataset.clear() (no items left)
            var clearRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of())
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.deleteDatasetItems(clearRequest, TEST_WORKSPACE, API_KEY);

            var finalVersion = getLatestVersion(datasetId);
            assertThat(finalVersion.itemsTotal()).isEqualTo(0);
        }
    }

    @Nested
    @DisplayName("Evaluators and Execution Policy:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class EvaluatorsAndExecutionPolicy {

        @Test
        @DisplayName("Success: Create items with evaluators and executionPolicy, then read them back")
        void createItems__whenEvaluatorsAndExecutionPolicy__thenFieldsReturned() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var evaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build(),
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.CODE_METRIC)
                            .config(JsonUtils.getJsonNodeFromString("{\"threshold\":0.5}"))
                            .build());

            var executionPolicy = ExecutionPolicy.builder()
                    .runsPerItem(3)
                    .passThreshold(2)
                    .build();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .evaluators(evaluators)
                    .executionPolicy(executionPolicy)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Read back
            var returnedItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "latest", API_KEY, TEST_WORKSPACE).content();
            assertThat(returnedItems).hasSize(1);

            var returnedItem = returnedItems.getFirst();
            assertThat(returnedItem.evaluators()).isEqualTo(evaluators);
            assertThat(returnedItem.executionPolicy()).isEqualTo(executionPolicy);
        }

        @Test
        @DisplayName("Success: Editing only evaluators bumps dataset version as modified")
        void applyChanges__whenOnlyEvaluatorsChanged__thenItemIsModified() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .evaluators(originalEvaluators)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);

            // Edit only evaluators — data stays the same
            var newEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.CODE_METRIC)
                            .config(JsonUtils.getJsonNodeFromString("{\"threshold\":0.8}"))
                            .build());

            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .evaluators(newEvaluators)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.itemsTotal()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(0);

            // Verify the evaluator was actually updated
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items.getFirst().evaluators()).isEqualTo(newEvaluators);
        }

        @Test
        @DisplayName("Success: Editing an item's evaluator and description containing JSON escape sequences round-trips (OPIK-6855)")
        void applyChanges__whenEvaluatorAndDescriptionContainJsonEscapeSequences__thenItemNotLostAndRoundTrips() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);

            // Edit the item with an evaluator prompt AND a description that contain newlines, an
            // escaped quote and a backslash — the characters ClickHouse's {:String} param
            // substitution would unescape. Before the fix this corrupted the stored evaluator JSON
            // (item silently dropped on read by the r2dbc driver) and made the description write
            // fail outright, so both fields are exercised here.
            var newEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(
                                    "{\"messages\":[{\"role\":\"SYSTEM\",\"content\":\"Line one.\\n\\nLine two with an agent's \\\"quoted\\\" word and a back\\\\slash.\"}],"
                                            + "\"schema\":[{\"name\":\"my assertion\",\"type\":\"BOOLEAN\",\"description\":\"my assertion\"}]}"))
                            .build());

            var newDescription = "Desc with \\n newline, \\t tab, a \\\"quote\\\" and a back\\\\slash";

            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .evaluators(newEvaluators)
                    .description(newDescription)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.itemsTotal()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);

            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();

            // Full-item comparison: the row must survive the round-trip and every field must be
            // preserved, with the new evaluators and description applied (volatile fields ignored).
            var expectedItem = v1Items.getFirst().toBuilder()
                    .evaluators(newEvaluators)
                    .description(newDescription)
                    .build();
            assertDatasetItemsInOrder(v2Items, List.of(expectedItem));
        }

        @Test
        @DisplayName("Success: Editing only executionPolicy bumps dataset version as modified")
        void applyChanges__whenOnlyExecutionPolicyChanged__thenItemIsModified() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalPolicy = ExecutionPolicy.builder()
                    .runsPerItem(1)
                    .passThreshold(1)
                    .build();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .executionPolicy(originalPolicy)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);

            // Edit only executionPolicy — data stays the same
            var newPolicy = ExecutionPolicy.builder()
                    .runsPerItem(5)
                    .passThreshold(3)
                    .build();

            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .executionPolicy(newPolicy)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.itemsTotal()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(0);

            // Verify the execution policy was actually updated
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items.getFirst().executionPolicy()).isEqualTo(newPolicy);
        }

        @Test
        @DisplayName("Success: Batch update evaluators and executionPolicy on items")
        void batchUpdate__whenEvaluatorsAndExecutionPolicy__thenFieldsUpdated() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            var newEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());
            var newPolicy = ExecutionPolicy.builder()
                    .runsPerItem(4)
                    .passThreshold(2)
                    .build();

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(v1Items.getFirst().id()))
                    .update(DatasetItemUpdate.builder()
                            .evaluators(newEvaluators)
                            .executionPolicy(newPolicy)
                            .build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).hasSize(1);

            var updatedItem = latestItems.getFirst();
            assertThat(updatedItem.evaluators()).isEqualTo(newEvaluators);
            assertThat(updatedItem.executionPolicy()).isEqualTo(newPolicy);
        }

        @Test
        @DisplayName("Error: Create items with invalid executionPolicy (runsPerItem > 100) should be rejected")
        void createItems__whenInvalidExecutionPolicy__thenReturn422() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var invalidPolicy = ExecutionPolicy.builder()
                    .runsPerItem(999)
                    .passThreshold(1)
                    .build();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"test\"")))
                    .executionPolicy(invalidPolicy)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();

            try (var response = datasetResourceClient.callCreateDatasetItems(batch, TEST_WORKSPACE, API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Success: Apply changes with version-level evaluators and executionPolicy, then fetch version")
        void applyChanges__whenVersionLevelEvaluatorsAndPolicy__thenVersionFieldsReturned() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create initial items to get a base version
            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);

            // Apply changes with version-level evaluators and executionPolicy
            var versionEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build(),
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.CODE_METRIC)
                            .config(JsonUtils.getJsonNodeFromString("{\"threshold\":0.5}"))
                            .build());

            var versionPolicy = ExecutionPolicy.builder()
                    .runsPerItem(3)
                    .passThreshold(2)
                    .build();

            var newItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .evaluators(versionEvaluators)
                    .executionPolicy(versionPolicy)
                    .tags(List.of("with-evaluators"))
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.evaluators()).isEqualTo(versionEvaluators);
            assertThat(version2.executionPolicy()).isEqualTo(versionPolicy);

            // Also verify via list versions API
            var versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE);
            var latestVersion = versions.content().getFirst();
            assertThat(latestVersion.evaluators()).isEqualTo(versionEvaluators);
            assertThat(latestVersion.executionPolicy()).isEqualTo(versionPolicy);
        }

        @Test
        @DisplayName("Success: Version-level evaluators/executionPolicy carry forward when bumping via item change")
        void applyChanges__whenBumpWithoutEvaluators__thenCarriedForwardFromBase() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Create initial items to get a base version
            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);

            // Set evaluators/executionPolicy on version via apply changes
            var versionEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());

            var versionPolicy = ExecutionPolicy.builder()
                    .runsPerItem(5)
                    .passThreshold(3)
                    .build();

            var newItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes1 = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .evaluators(versionEvaluators)
                    .executionPolicy(versionPolicy)
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes1, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.evaluators()).isEqualTo(versionEvaluators);
            assertThat(version2.executionPolicy()).isEqualTo(versionPolicy);

            // Now bump again WITHOUT setting evaluators/executionPolicy — they should carry forward
            var anotherItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes2 = DatasetItemChanges.builder()
                    .baseVersion(version2.id())
                    .addedItems(List.of(anotherItem))
                    .build();

            var version3 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes2, false, API_KEY, TEST_WORKSPACE);

            assertThat(version3.evaluators()).isEqualTo(versionEvaluators);
            assertThat(version3.executionPolicy()).isEqualTo(versionPolicy);
        }

        @Test
        @DisplayName("Success: clearExecutionPolicy removes item-level execution policy")
        void applyChanges__whenClearExecutionPolicy__thenPolicyIsRemoved() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalPolicy = ExecutionPolicy.builder()
                    .runsPerItem(5)
                    .passThreshold(3)
                    .build();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .executionPolicy(originalPolicy)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);
            assertThat(v1Items.getFirst().executionPolicy()).isEqualTo(originalPolicy);

            // Edit with clearExecutionPolicy=true
            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .clearExecutionPolicy(true)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(1);
            assertThat(v2Items.getFirst().executionPolicy()).isNull();
        }

        @Test
        @DisplayName("Success: clearExecutionPolicy removes version-level execution policy")
        void applyChanges__whenClearExecutionPolicyOnVersion__thenVersionPolicyIsRemoved() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);

            // Set execution policy on version
            var versionPolicy = ExecutionPolicy.builder()
                    .runsPerItem(5)
                    .passThreshold(3)
                    .build();

            var newItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes1 = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .executionPolicy(versionPolicy)
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes1, false, API_KEY, TEST_WORKSPACE);
            assertThat(version2.executionPolicy()).isEqualTo(versionPolicy);

            // Now clear the version-level execution policy
            var anotherItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes2 = DatasetItemChanges.builder()
                    .baseVersion(version2.id())
                    .addedItems(List.of(anotherItem))
                    .clearExecutionPolicy(true)
                    .build();

            var version3 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes2, false, API_KEY, TEST_WORKSPACE);
            assertThat(version3.executionPolicy()).isNull();
        }

        @Test
        @DisplayName("Success: empty evaluators list on item clears evaluators")
        void applyChanges__whenEmptyEvaluatorsOnItem__thenEvaluatorsIsNull() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .evaluators(originalEvaluators)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);
            assertThat(v1Items.getFirst().evaluators()).isEqualTo(originalEvaluators);

            // Edit with empty evaluators list to clear them
            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .evaluators(List.of())
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(1);
            assertThat(v2Items.getFirst().evaluators()).isNull();
        }

        @Test
        @DisplayName("Success: empty evaluators list on version clears evaluators")
        void applyChanges__whenEmptyEvaluatorsOnVersion__thenVersionEvaluatorsIsNull() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);

            // Set evaluators on version
            var versionEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());

            var newItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes1 = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .addedItems(List.of(newItem))
                    .evaluators(versionEvaluators)
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes1, false, API_KEY, TEST_WORKSPACE);
            assertThat(version2.evaluators()).isEqualTo(versionEvaluators);

            // Now pass empty evaluators list to clear them
            var anotherItem = DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build();

            var changes2 = DatasetItemChanges.builder()
                    .baseVersion(version2.id())
                    .addedItems(List.of(anotherItem))
                    .evaluators(List.of())
                    .build();

            var version3 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes2, false, API_KEY, TEST_WORKSPACE);
            assertThat(version3.evaluators()).isNull();
        }

        @Test
        @DisplayName("Success: Apply changes with null baseVersion creates first version with evaluators and executionPolicy")
        void applyChanges__whenNullBaseVersion__thenFirstVersionCreatedWithEvaluatorsAndPolicy() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var versionEvaluators = List.of(
                    EvaluatorItem.builder()
                            .name(UUID.randomUUID().toString())
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"))
                            .build());

            var versionPolicy = ExecutionPolicy.builder()
                    .runsPerItem(3)
                    .passThreshold(2)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(null)
                    .evaluators(versionEvaluators)
                    .executionPolicy(versionPolicy)
                    .tags(List.of("initial"))
                    .changeDescription("First version with evaluators")
                    .build();

            var version1 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, true, API_KEY, TEST_WORKSPACE);

            assertThat(version1).isNotNull();
            assertThat(version1.itemsTotal()).isZero();
            assertThat(version1.evaluators()).isEqualTo(versionEvaluators);
            assertThat(version1.executionPolicy()).isEqualTo(versionPolicy);
            assertThat(version1.tags()).contains("initial", DatasetVersionService.LATEST_TAG);
        }
    }

    @Nested
    @DisplayName("Description Field:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DescriptionField {

        @Test
        @DisplayName("Success: Create items with description, then read them back")
        void createItems__whenDescription__thenFieldReturned() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var description = "This is a test case description for " + UUID.randomUUID();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .description(description)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            // Read back
            var returnedItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "latest", API_KEY, TEST_WORKSPACE).content();
            assertThat(returnedItems).hasSize(1);

            var returnedItem = returnedItems.getFirst();
            var expectedItem = items.getFirst().toBuilder()
                    .id(returnedItem.id())
                    .build();
            assertDatasetItem(returnedItem, expectedItem);
        }

        @Test
        @DisplayName("Success: Editing only description bumps dataset version as modified")
        void applyChanges__whenOnlyDescriptionChanged__thenItemIsModified() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalDescription = "Original description " + UUID.randomUUID();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .description(originalDescription)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);
            assertThat(v1Items.getFirst().description()).isEqualTo(originalDescription);

            // Edit only description — data stays the same
            var newDescription = "Updated description " + UUID.randomUUID();

            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .description(newDescription)
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            var version2 = datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            assertThat(version2.itemsTotal()).isEqualTo(1);
            assertThat(version2.itemsModified()).isEqualTo(1);
            assertThat(version2.itemsAdded()).isEqualTo(0);
            assertThat(version2.itemsDeleted()).isEqualTo(0);

            // Verify the description was actually updated
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items.getFirst().description()).isEqualTo(newDescription);
        }

        @Test
        @DisplayName("Success: Batch update description on items")
        void batchUpdate__whenDescription__thenFieldUpdated() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();

            var newDescription = "Batch updated description " + UUID.randomUUID();

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(v1Items.getFirst().id()))
                    .update(DatasetItemUpdate.builder()
                            .description(newDescription)
                            .build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).hasSize(1);

            var updatedItem = latestItems.getFirst();
            assertThat(updatedItem.description()).isEqualTo(newDescription);
        }

        @Test
        @DisplayName("Success: empty string description clears item description via applyChanges")
        void applyChanges__whenEmptyDescription__thenDescriptionIsCleared() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalDescription = "Description to clear " + UUID.randomUUID();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .description(originalDescription)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, version1.versionHash(),
                    DatasetVersionTag.builder().tag("v1").build(), API_KEY, TEST_WORKSPACE);

            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v1", API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);
            assertThat(v1Items.getFirst().description()).isEqualTo(originalDescription);

            var editedItem = DatasetItemEdit.builder()
                    .id(v1Items.getFirst().id())
                    .description("")
                    .build();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .editedItems(List.of(editedItem))
                    .tags(List.of("v2"))
                    .build();

            datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, API_KEY, TEST_WORKSPACE);

            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, "v2", API_KEY, TEST_WORKSPACE).content();
            assertThat(v2Items).hasSize(1);
            assertThat(v2Items.getFirst().description()).isNull();
        }

        @Test
        @DisplayName("Success: empty string description clears item description via batch update")
        void batchUpdate__whenEmptyDescription__thenDescriptionIsCleared() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            var originalDescription = "Batch description to clear " + UUID.randomUUID();

            var items = List.of(DatasetItem.builder()
                    .source(DatasetItemSource.SDK)
                    .data(Map.of("input", JsonUtils.getJsonNodeFromString("\"" + UUID.randomUUID() + "\"")))
                    .description(originalDescription)
                    .build());

            var batch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build();
            datasetResourceClient.createDatasetItems(batch, TEST_WORKSPACE, API_KEY);

            var version1 = getLatestVersion(datasetId);
            var v1Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, version1.versionHash(), API_KEY, TEST_WORKSPACE).content();
            assertThat(v1Items).hasSize(1);
            assertThat(v1Items.getFirst().description()).isEqualTo(originalDescription);

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(v1Items.getFirst().id()))
                    .update(DatasetItemUpdate.builder()
                            .description("")
                            .build())
                    .build();
            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            var latestItems = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();
            assertThat(latestItems).hasSize(1);
            assertThat(latestItems.getFirst().description()).isNull();
        }
    }

    @Nested
    @DisplayName("Atomic version count updates (OPIK-7707):")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AtomicVersionCountUpdates {

        private int incrementCounts(UUID versionId, int total, int added, int modified, int deleted) {
            return mySqlTemplate.inTransaction(WRITE, handle -> handle.attach(DatasetVersionDAO.class)
                    .incrementCounts(versionId, total, added, modified, deleted, WORKSPACE_ID, USER));
        }

        private void awaitBarrier(CyclicBarrier barrier) {
            try {
                barrier.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException(e);
            }
        }

        @Test
        @DisplayName("Success: single-batch append accumulates the full counter triple")
        void insertItems__whenAppendingToExistingVersion__thenCountersAccumulate() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);

            var seed = getLatestVersion(datasetId);
            assertThat(seed.itemsTotal()).isEqualTo(3);
            assertThat(seed.itemsAdded()).isEqualTo(3);
            assertThat(seed.itemsModified()).isZero();

            // 2 brand-new items plus a re-send of an existing one: only the new items move itemsTotal.
            var existingItem = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 10, seed.versionHash(), API_KEY, TEST_WORKSPACE).content().getFirst();
            var items = new ArrayList<>(generateDatasetItems(2));
            items.add(existingItem);

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .build(), TEST_WORKSPACE, API_KEY);

            var updated = getLatestVersion(datasetId);
            assertThat(updated.id()).isEqualTo(seed.id());
            assertThat(updated.itemsTotal()).isEqualTo(5); // 3 + 2 new (the update doesn't count)
            assertThat(updated.itemsAdded()).isEqualTo(5);
            assertThat(updated.itemsModified()).isEqualTo(1);
            assertThat(updated.itemsDeleted()).isZero();
        }

        @Test
        @DisplayName("Success: concurrent increments are exact without the per-dataset lock")
        void incrementCounts__whenConcurrentWritersBypassTheLock__thenCountersAreExact() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            UUID versionId = getLatestVersion(datasetId).id();

            // Hit the DAO directly so withDatasetVersionLock is out of the picture entirely: this is what
            // proves the arithmetic itself is atomic rather than merely serialized by the lock. The old
            // read-modify-write would lose updates here.
            int writers = 8;
            int incrementsPerWriter = 25;

            ExecutorService executor = Executors.newFixedThreadPool(writers);
            CyclicBarrier barrier = new CyclicBarrier(writers);
            try {
                IntStream.range(0, writers)
                        .mapToObj(i -> CompletableFuture.runAsync(() -> {
                            awaitBarrier(barrier);
                            for (int n = 0; n < incrementsPerWriter; n++) {
                                incrementCounts(versionId, 1, 1, 2, 0);
                            }
                        }, executor))
                        .toList()
                        .forEach(CompletableFuture::join);
            } finally {
                executor.shutdown();
                try {
                    executor.awaitTermination(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            int expectedIncrements = writers * incrementsPerWriter;
            var version = getLatestVersion(datasetId);
            assertThat(version.itemsTotal()).isEqualTo(1 + expectedIncrements);
            assertThat(version.itemsAdded()).isEqualTo(1 + expectedIncrements);
            assertThat(version.itemsModified()).isEqualTo(2 * expectedIncrements);
        }

        @Test
        @DisplayName("Success: NULL counters are treated as zero rather than staying NULL")
        void incrementCounts__whenCountersAreNull__thenTreatedAsZero() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            UUID versionId = getLatestVersion(datasetId).id();

            // The counter columns are `INT DEFAULT 0` -- nullable, since DEFAULT only applies when the
            // column is omitted on INSERT. A bare `col + :delta` would leave NULL as NULL, which then
            // unboxes to an NPE on the Integer-typed record. The absolute update this replaced happened
            // to repair a NULL by overwriting it, so the increment has to COALESCE explicitly.
            int nulled = mySqlTemplate.inTransaction(WRITE, handle -> handle.createUpdate("""
                    UPDATE dataset_versions
                    SET items_total = NULL, items_added = NULL, items_modified = NULL, items_deleted = NULL
                    WHERE id = :version_id AND workspace_id = :workspace_id
                    """)
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", WORKSPACE_ID)
                    .execute());
            assertThat(nulled).isOne();

            assertThat(incrementCounts(versionId, 3, 3, 1, 0)).isOne();

            var updated = getLatestVersion(datasetId);
            assertThat(updated)
                    .extracting(DatasetVersion::itemsTotal, DatasetVersion::itemsAdded,
                            DatasetVersion::itemsModified, DatasetVersion::itemsDeleted)
                    .containsExactly(3, 3, 1, 0);
        }

        @Test
        @DisplayName("Success: increment against an unknown version affects no rows")
        void incrementCounts__whenVersionDoesNotExist__thenNoRowsAffected() {
            assertThat(incrementCounts(UUID.randomUUID(), 1, 1, 0, 0)).isZero();
        }

        @Test
        @DisplayName("Success: increment scoped to another workspace affects no rows")
        void incrementCounts__whenVersionBelongsToAnotherWorkspace__thenNoRowsAffected() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            var seed = getLatestVersion(datasetId);

            // Real version id, wrong workspace: the workspace predicate must keep the update from matching, which is
            // what lets both count-update helpers detect a missing/foreign version from the affected-row count alone.
            int updated = mySqlTemplate.inTransaction(WRITE, handle -> handle.attach(DatasetVersionDAO.class)
                    .incrementCounts(seed.id(), 1, 1, 0, 0, UUID.randomUUID().toString(), USER));

            assertThat(updated).isZero();
            assertThat(getLatestVersion(datasetId).itemsTotal()).isEqualTo(seed.itemsTotal());
        }

        @Test
        @DisplayName("Success: a version left at the not-migrated sentinel is never incremented")
        void incrementCounts__whenVersionHoldsNotMigratedSentinel__thenNoRowsAffected() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 3);
            UUID versionId = getLatestVersion(datasetId).id();

            // Liquibase 000046 leaves pre-versioning datasets at items_total = -1 until the backfill runs, and
            // findVersionsNeedingItemsTotalMigration selects on exactly that value. Adding a delta would both
            // corrupt the counter and hide the row from the backfill forever, so the increment must skip it.
            int sentinelled = mySqlTemplate.inTransaction(WRITE, handle -> handle.createUpdate("""
                    UPDATE dataset_versions
                    SET items_total = :sentinel
                    WHERE id = :version_id AND workspace_id = :workspace_id
                    """)
                    .bind("sentinel", DatasetVersionDAO.ITEMS_TOTAL_NOT_MIGRATED)
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", WORKSPACE_ID)
                    .execute());
            assertThat(sentinelled).isOne();

            assertThat(incrementCounts(versionId, 5, 5, 0, 0)).isZero();

            // Still exactly the sentinel: untouched, so the backfill will still find it.
            assertThat(getLatestVersion(datasetId).itemsTotal())
                    .isEqualTo(DatasetVersionDAO.ITEMS_TOTAL_NOT_MIGRATED);
        }

        @Test
        @DisplayName("Error: insert whose version is left at the sentinel surfaces 404, not a silent success")
        void insertItems__whenCountUpdateMatchesNoRow__thenNotFound() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 2);
            UUID versionId = getLatestVersion(datasetId).id();

            // Reaching the `updated == 0` guard through the public API needs a version that still resolves as
            // "latest" (so the insert appends rather than minting a new version) but that the count UPDATE
            // refuses to match. The not-migrated sentinel is exactly that state: an un-backfilled version being
            // written to before the migration job has reached it.
            mySqlTemplate.inTransaction(WRITE, handle -> handle.createUpdate("""
                    UPDATE dataset_versions
                    SET items_total = :sentinel
                    WHERE id = :version_id AND workspace_id = :workspace_id
                    """)
                    .bind("sentinel", DatasetVersionDAO.ITEMS_TOTAL_NOT_MIGRATED)
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", WORKSPACE_ID)
                    .execute());

            try (var response = datasetResourceClient.callCreateDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(generateDatasetItems(1))
                    .build(), TEST_WORKSPACE, API_KEY)) {

                // Surfacing this beats the alternatives: silently dropping the counter update, or corrupting the
                // sentinel so the backfill never reconciles the row.
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }

            assertThat(getLatestVersion(datasetId).itemsTotal())
                    .isEqualTo(DatasetVersionDAO.ITEMS_TOTAL_NOT_MIGRATED);
        }
    }

    @Nested
    @DisplayName("Lightweight version-id lookups (DAO):")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class LightweightVersionIdLookups {

        private Optional<UUID> findVersionIdByTag(UUID datasetId, String tag, String workspaceId) {
            return mySqlTemplate.inTransaction(READ_ONLY, handle -> handle.attach(DatasetVersionDAO.class)
                    .findVersionIdByTag(datasetId, tag, workspaceId));
        }

        private Optional<UUID> findVersionIdByHash(UUID datasetId, String versionHash, String workspaceId) {
            return mySqlTemplate.inTransaction(READ_ONLY, handle -> handle.attach(DatasetVersionDAO.class)
                    .findVersionIdByHash(datasetId, versionHash, workspaceId));
        }

        @Test
        @DisplayName("findVersionIdByTag: returns latest version's id for the 'latest' tag")
        void findVersionIdByTag__whenLatestTag__thenReturnsVersionId() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var expected = getLatestVersion(datasetId);

            var actual = findVersionIdByTag(datasetId, DatasetVersionService.LATEST_TAG, WORKSPACE_ID);

            assertThat(actual).contains(expected.id());
        }

        @Test
        @DisplayName("findVersionIdByTag: tracks the latest version across multiple writes")
        void findVersionIdByTag__whenNewVersionCreated__thenReturnsNewestId() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var v1 = getLatestVersion(datasetId);
            createDatasetItems(datasetId, 1);
            var v2 = getLatestVersion(datasetId);
            assertThat(v1.id()).isNotEqualTo(v2.id());

            var actual = findVersionIdByTag(datasetId, DatasetVersionService.LATEST_TAG, WORKSPACE_ID);

            assertThat(actual).contains(v2.id());
        }

        @Test
        @DisplayName("findVersionIdByTag: returns the version a custom tag points to")
        void findVersionIdByTag__whenCustomTag__thenReturnsTaggedVersionId() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var v1 = getLatestVersion(datasetId);
            datasetResourceClient.createVersionTag(datasetId, v1.versionHash(),
                    DatasetVersionTag.builder().tag("stable").build(), API_KEY, TEST_WORKSPACE);
            createDatasetItems(datasetId, 1);
            var v2 = getLatestVersion(datasetId);

            assertThat(findVersionIdByTag(datasetId, "stable", WORKSPACE_ID)).contains(v1.id());
            assertThat(findVersionIdByTag(datasetId, DatasetVersionService.LATEST_TAG, WORKSPACE_ID))
                    .contains(v2.id());
        }

        @Test
        @DisplayName("findVersionIdByTag: returns empty for unknown tag")
        void findVersionIdByTag__whenTagUnknown__thenEmpty() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            assertThat(findVersionIdByTag(datasetId, "nonexistent", WORKSPACE_ID)).isEmpty();
        }

        @Test
        @DisplayName("findVersionIdByTag: returns empty for another workspace (workspace isolation)")
        void findVersionIdByTag__whenDifferentWorkspace__thenEmpty() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            assertThat(findVersionIdByTag(datasetId, DatasetVersionService.LATEST_TAG, UUID.randomUUID().toString()))
                    .isEmpty();
        }

        @Test
        @DisplayName("findVersionIdByHash: returns version id for an existing hash")
        void findVersionIdByHash__whenHashExists__thenReturnsVersionId() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var expected = getLatestVersion(datasetId);

            var actual = findVersionIdByHash(datasetId, expected.versionHash(), WORKSPACE_ID);

            assertThat(actual).contains(expected.id());
        }

        @Test
        @DisplayName("findVersionIdByHash: returns empty for unknown hash")
        void findVersionIdByHash__whenHashUnknown__thenEmpty() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            assertThat(findVersionIdByHash(datasetId, "deadbeef", WORKSPACE_ID)).isEmpty();
        }

        @Test
        @DisplayName("findVersionIdByHash: returns empty for another workspace (workspace isolation)")
        void findVersionIdByHash__whenDifferentWorkspace__thenEmpty() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            var version = getLatestVersion(datasetId);

            assertThat(findVersionIdByHash(datasetId, version.versionHash(), UUID.randomUUID().toString()))
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("Concurrent Uploads (OPIK-7264):")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ConcurrentUploads {

        private List<DatasetItem> buildManualItems(int count, String tag) {
            return IntStream.range(0, count)
                    .mapToObj(i -> DatasetItem.builder()
                            .id(null)
                            .source(DatasetItemSource.MANUAL)
                            .traceId(null)
                            .spanId(null)
                            .data(Map.of(
                                    "input", JsonUtils.getJsonNodeFromString("\"" + tag + "-input-" + i + "\""),
                                    "output", JsonUtils.getJsonNodeFromString("\"" + tag + "-output-" + i + "\"")))
                            .build())
                    .toList();
        }

        private DatasetItemBatch buildBatch(UUID datasetId, UUID batchGroupId, int count, String tag) {
            return DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(buildManualItems(count, tag))
                    .batchGroupId(batchGroupId)
                    .build();
        }

        // Reads back every 'input' value in the latest version so tests can assert on row identity,
        // not just the aggregate count (a loss-plus-duplication regression keeps the count intact).
        private Set<String> latestInputValues(UUID datasetId, int pageSize) {
            return datasetResourceClient.getDatasetItems(datasetId, 1, pageSize, null, API_KEY, TEST_WORKSPACE)
                    .content().stream()
                    .map(item -> item.data().get("input").asText())
                    .collect(Collectors.toSet());
        }

        // Blocks until every worker thread has reached the barrier, then releases them together, so the
        // HTTP calls genuinely overlap instead of drifting apart when the CI node is loaded.
        private void awaitBarrier(CyclicBarrier barrier) {
            try {
                barrier.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (BrokenBarrierException | java.util.concurrent.TimeoutException e) {
                throw new IllegalStateException(e);
            }
        }

        private List<Integer> runParallel(List<DatasetItemBatch> batches) {
            ExecutorService executor = Executors.newFixedThreadPool(batches.size());
            CyclicBarrier barrier = new CyclicBarrier(batches.size());
            try {
                List<CompletableFuture<Integer>> futures = batches.stream()
                        .map(batch -> CompletableFuture.supplyAsync(() -> {
                            awaitBarrier(barrier);
                            try (var response = datasetResourceClient.callCreateDatasetItems(batch, TEST_WORKSPACE,
                                    API_KEY)) {
                                return response.getStatus();
                            }
                        }, executor))
                        .toList();

                return futures.stream().map(CompletableFuture::join).toList();
            } finally {
                executor.shutdown();
                try {
                    executor.awaitTermination(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private long latestItemCount(UUID datasetId) {
            return datasetResourceClient.getDatasetItems(datasetId, 1, 1, null, API_KEY, TEST_WORKSPACE).total();
        }

        @Test
        @DisplayName("Bug B: parallel uploads with distinct batch_group_ids don't lose rows")
        void parallelDistinctBatchGroups__thenNoRowsLost() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            // Seed an initial version so writers branch off a shared base.
            createDatasetItems(datasetId, 1);

            int writers = 8;
            int perWriter = 5;
            List<DatasetItemBatch> batches = IntStream.range(0, writers)
                    .mapToObj(i -> buildBatch(datasetId, UUID.randomUUID(), perWriter, "w" + i))
                    .toList();

            List<Integer> statuses = runParallel(batches);

            assertThat(statuses).allMatch(status -> status == 204);
            // Each writer branched off the same base (1 item) and added its own items; serialized
            // application means the latest reflects the seed + every writer's rows.
            assertThat(latestItemCount(datasetId)).isEqualTo(1L + (long) writers * perWriter);

            // Assert on row identity, not just the count: a bug that drops one writer's rows while
            // duplicating another's would keep the total but lose a distinct tag. Every writer's inputs
            // (w0-input-0..w7-input-4) must survive in the latest version.
            Set<String> expectedInputs = IntStream.range(0, writers)
                    .boxed()
                    .flatMap(w -> IntStream.range(0, perWriter).mapToObj(i -> "w" + w + "-input-" + i))
                    .collect(Collectors.toSet());
            assertThat(latestInputValues(datasetId, 1 + writers * perWriter)).containsAll(expectedInputs);
        }

        @Test
        @DisplayName("Bug A: parallel uploads sharing a batch_group_id don't 500 or duplicate the version")
        void parallelSharedBatchGroup__thenNoErrorAndSingleVersion() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);

            UUID sharedBatchGroupId = UUID.randomUUID();
            int writers = 8;
            int perWriter = 5;
            List<DatasetItemBatch> batches = IntStream.range(0, writers)
                    .mapToObj(i -> buildBatch(datasetId, sharedBatchGroupId, perWriter, "s" + i))
                    .toList();

            List<Integer> statuses = runParallel(batches);

            assertThat(statuses).allMatch(status -> status == 204);

            // All writers share one batch_group_id -> they must collapse into exactly ONE new version
            // (not one per writer), and the subsequent findLatestByBatchGroupId lookup must not throw.
            // The seed created 1 version; the shared group adds exactly 1 more.
            List<DatasetVersion> versions = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE)
                    .content();
            assertThat(versions).hasSize(2);

            // Exercise the deterministic ORDER BY id DESC LIMIT 1 in findLatestByBatchGroupId: the shared
            // group must resolve to a single 'latest' version holding every writer's rows. Asserting the
            // resolved latest version's itemsTotal (not just the dataset row count) fails if the lookup
            // ever returns a stale/losing branch instead of the newest one for the batch group.
            List<DatasetVersion> latest = versions.stream().filter(DatasetVersion::isLatest).toList();
            assertThat(latest).hasSize(1);
            assertThat(latest.getFirst().itemsTotal()).isEqualTo(1 + writers * perWriter);
            assertThat(latestItemCount(datasetId)).isEqualTo(1L + (long) writers * perWriter);

            // Row identity: every writer's distinct inputs must survive the collapse.
            Set<String> expectedInputs = IntStream.range(0, writers)
                    .boxed()
                    .flatMap(w -> IntStream.range(0, perWriter).mapToObj(i -> "s" + w + "-input-" + i))
                    .collect(Collectors.toSet());
            assertThat(latestInputValues(datasetId, 1 + writers * perWriter)).containsAll(expectedInputs);
        }

        @Test
        @DisplayName("Parallel uploads to different datasets stay independent (lock is per-dataset)")
        void parallelDifferentDatasets__thenAllSucceed() {
            int datasets = 4;
            int perDataset = 5;
            List<UUID> datasetIds = IntStream.range(0, datasets)
                    .mapToObj(i -> {
                        var id = createDataset(UUID.randomUUID().toString());
                        createDatasetItems(id, 1);
                        return id;
                    })
                    .toList();

            List<DatasetItemBatch> batches = datasetIds.stream()
                    .map(id -> buildBatch(id, UUID.randomUUID(), perDataset, "d"))
                    .toList();

            List<Integer> statuses = runParallel(batches);

            assertThat(statuses).allMatch(status -> status == 204);
            datasetIds.forEach(id -> assertThat(latestItemCount(id)).isEqualTo(1L + perDataset));
        }

        @Test
        @DisplayName("applyDeltaChanges: concurrent override=false writers don't clobber each other (OPIK-7264)")
        void parallelApplyDeltaChanges__thenNoClobber() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 1);
            UUID baseVersionId = getLatestVersion(datasetId).id();

            // All writers branch off the same current latest with override=false. Now that
            // applyDeltaChanges runs under the per-dataset lock, they serialize: exactly one wins and
            // moves 'latest'; the rest see a stale base and get a 409 instead of silently clobbering the
            // winner (the pre-lock behavior). The CAS-specific ERROR_LATEST_MOVED path is a lock-lease
            // backstop that can't be reached deterministically through the HTTP API and is covered by a
            // service-level test in OPIK-7383.
            int writers = 6;
            List<DatasetItemChanges> changes = IntStream.range(0, writers)
                    .mapToObj(i -> DatasetItemChanges.builder()
                            .baseVersion(baseVersionId)
                            .addedItems(buildManualItems(3, "a" + i))
                            .changeDescription("concurrent apply " + i)
                            .build())
                    .toList();

            ExecutorService executor = Executors.newFixedThreadPool(writers);
            CyclicBarrier barrier = new CyclicBarrier(writers);
            List<Integer> statuses;
            try {
                statuses = changes.stream()
                        .map(c -> CompletableFuture.supplyAsync(() -> {
                            awaitBarrier(barrier);
                            try (var response = datasetResourceClient.callApplyDatasetItemChanges(
                                    datasetId, c, false, API_KEY, TEST_WORKSPACE)) {
                                return response.getStatus();
                            }
                        }, executor))
                        .toList()
                        .stream().map(CompletableFuture::join).toList();
            } finally {
                executor.shutdown();
                try {
                    executor.awaitTermination(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            // Exactly one writer wins (2xx); every other loses on the stale-base check with a 409.
            // No 5xx, and no silent success that would indicate a clobber.
            assertThat(statuses).filteredOn(status -> status == 200 || status == 201).hasSize(1);
            assertThat(statuses).filteredOn(status -> status == HttpStatus.SC_CONFLICT).hasSize(writers - 1);
            assertThat(statuses).noneMatch(status -> status >= 500);

            // The winner created exactly one new version on top of the seed; its 3 rows landed in latest.
            assertThat(datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE).total()).isEqualTo(2L);
            assertThat(latestItemCount(datasetId)).isEqualTo(1L + 3L);
        }

        @Test
        @DisplayName("Concurrent appends sharing a stable id: itemsTotal matches the rows actually stored")
        void concurrentAppendsSharingStableId__thenItemsTotalMatchesStoredRows() {
            var datasetId = createDataset(UUID.randomUUID().toString());

            // Establish the group version and get a server-issued stable id to re-send. Seeding first
            // means every racing batch below takes the unlocked append branch.
            UUID sharedBatchGroupId = UUID.randomUUID();
            var seedBatch = buildBatch(datasetId, sharedBatchGroupId, 1, "seed");
            try (var response = datasetResourceClient.callCreateDatasetItems(seedBatch, TEST_WORKSPACE, API_KEY)) {
                assertThat(response.getStatus()).isEqualTo(204);
            }

            var seeded = datasetResourceClient.getDatasetItems(datasetId, 1, 10, null, API_KEY, TEST_WORKSPACE)
                    .content();
            UUID sharedItemId = seeded.stream()
                    .filter(item -> "seed-input-0".equals(item.data().get("input").asText()))
                    .map(DatasetItem::id)
                    .findFirst()
                    .orElseThrow();

            long rowsBefore = latestItemCount(datasetId);

            // Every writer re-sends the SAME stable id (the documented upsert key). This is the SDK-retry shape the
            // reviewer flagged: with the append unlocked, each batch can classify the id as new
            // (findExistingRowIds sees the pre-existing row, but concurrent siblings do not see each
            // other) and each increments items_total, while ReplacingMergeTree keeps a single row.
            int writers = 6;
            List<DatasetItemBatch> batches = IntStream.range(0, writers)
                    .mapToObj(i -> DatasetItemBatch.builder()
                            .datasetId(datasetId)
                            .batchGroupId(sharedBatchGroupId)
                            .items(List.of(DatasetItem.builder()
                                    .id(sharedItemId)
                                    .source(DatasetItemSource.MANUAL)
                                    .traceId(null)
                                    .spanId(null)
                                    .data(Map.of(
                                            "input", JsonUtils.getJsonNodeFromString("\"retry-input\""),
                                            "output", JsonUtils.getJsonNodeFromString("\"retry-output-" + i + "\"")))
                                    .build()))
                            .build())
                    .toList();

            List<Integer> statuses = runParallel(batches);
            assertThat(statuses).allMatch(status -> status == 204);

            // Re-sending an existing id is an update, not an insert, so the row count must not move.
            long rowsAfter = latestItemCount(datasetId);
            assertThat(rowsAfter).isEqualTo(rowsBefore);

            // The stored rows are ground truth: itemsTotal on the group's version must agree with them.
            DatasetVersion groupVersion = datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE)
                    .content().stream()
                    .max(Comparator.comparing(DatasetVersion::createdAt))
                    .orElseThrow();
            assertThat(groupVersion.itemsTotal()).isEqualTo((int) rowsAfter);
        }
    }

    @Nested
    @DisplayName("Page reads bounded by page size (OPIK-8109):")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class BoundedPageReads {

        /**
         * Sorts ahead of any generated id under {@code ORDER BY dataset_item_id DESC}, so a backdated item
         * wrongly admitted by phase 1 necessarily consumes the first slot of the requested page.
         */
        private static final String BACKDATED_ITEM_ID = "ffffffff-ffff-ffff-ffff-ffffffffffff";

        /** Item-level vs snapshot-row metadata for the alias-binding fixture; every pair differs. */
        private static final String DIVERGENT_ITEM_ID = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
        private static final String DIVERGENT_ROW_ID = "11111111-1111-1111-1111-111111111111";
        private static final String ITEM_LEVEL_USER = "item-level-user";
        private static final String ROW_LEVEL_USER = "row-level-user";
        private static final String ITEM_LEVEL_TIME = "2020-01-01 00:00:00";
        private static final String ROW_LEVEL_TIME = "2039-01-01 00:00:00";

        private void createTaggedItems(UUID datasetId, int count, String tag) {
            var items = IntStream.range(0, count)
                    .mapToObj(i -> DatasetItem.builder()
                            .id(null)
                            .source(DatasetItemSource.MANUAL)
                            .data(Map.of(
                                    "tag", JsonUtils.readTree("\"" + tag + "\""),
                                    "input", JsonUtils.readTree("\"row-" + i + "\"")))
                            .build())
                    .toList();

            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(items)
                    .batchGroupId(UUID.randomUUID())
                    .build(), TEST_WORKSPACE, API_KEY);
        }

        /**
         * Adds a second, newer physical row for every item in a version, with {@code data['tag']} rewritten.
         * <p>
         * The engine's deduplication key is {@code (workspace_id, dataset_id, dataset_version_id, id)}, so two
         * rows sharing a {@code dataset_item_id} but holding different physical {@code id}s are never collapsed
         * by a merge. That is exactly why the read deduplicates with {@code LIMIT 1 BY dataset_item_id} rather
         * than by {@code id}, and it is the only state in which the two-phase read's filter handling is
         * observable: with the filter applied only when resolving the page's ids, the superseding row is what
         * gets returned.
         */
        private void addSupersedingRow(UUID datasetId, UUID versionId, String newTag) {
            String sql = """
                    INSERT INTO dataset_item_versions
                        (id, dataset_item_id, dataset_id, dataset_version_id, data, source,
                         item_created_at, item_last_updated_at, item_created_by, item_last_updated_by,
                         created_at, last_updated_at, created_by, last_updated_by, workspace_id)
                    SELECT
                        toString(generateUUIDv4()),
                        dataset_item_id,
                        dataset_id,
                        dataset_version_id,
                        mapUpdate(data, map('tag', :new_tag)),
                        source,
                        item_created_at,
                        item_last_updated_at + toIntervalSecond(60),
                        item_created_by,
                        item_last_updated_by,
                        created_at,
                        last_updated_at + toIntervalSecond(60),
                        created_by,
                        last_updated_by,
                        workspace_id
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id = :dataset_id
                    AND dataset_version_id = :version_id
                    """;

            clickHouseTemplate.nonTransaction(connection -> {
                Statement statement = connection.createStatement(sql)
                        .bind("new_tag", "\"" + newTag + "\"")
                        .bind("dataset_id", datasetId.toString())
                        .bind("version_id", versionId.toString())
                        .bind("workspace_id", WORKSPACE_ID);

                return Mono.from(statement.execute());
            }).block();
        }

        @Test
        @DisplayName("Filtered page never returns a row that fails the filter, even when a newer row supersedes it")
        void filteredPage__whenSupersedingRowFailsTheFilter__thenItIsNotReturned() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 3, "keep");
            var version = getLatestVersion(datasetId);

            // Two rows per item now: the original tagged "keep", and a newer one tagged "superseded".
            addSupersedingRow(datasetId, version.id(), "superseded");

            var filter = new DatasetItemFilter(DatasetItemField.DATA, Operator.CONTAINS, "tag", "keep");
            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY,
                    TEST_WORKSPACE);

            assertThat(page.content()).isNotEmpty();
            assertThat(page.content())
                    .as("""
                            Filters are applied before deduplication, so a filtered page only ever contains rows \
                            that match. If phase 2 of the two-phase read omits the filters, the id is selected \
                            from the matching older row but resolved to the newer one, and the caller receives \
                            rows it filtered out.""")
                    .allSatisfy(item -> assertThat(item.data().get("tag").asText())
                            .contains("keep")
                            .doesNotContain("superseded"));
        }

        @Test
        @DisplayName("Pages are ordered by id descending and disjoint across the whole version")
        void pages__areOrderedAndDisjoint() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 25);

            var seen = new ArrayList<UUID>();
            for (int page = 1; page <= 3; page++) {
                var content = datasetResourceClient.getDatasetItems(
                        datasetId, page, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE).content();

                assertThat(content)
                        .as("page %d must be ordered by id descending, matching the query's leading sort key",
                                page)
                        .isSortedAccordingTo(
                                Comparator.comparing((DatasetItem item) -> item.id().toString()).reversed());

                content.forEach(item -> seen.add(item.id()));
            }

            assertThat(seen)
                    .as("paging through the version must visit every item exactly once")
                    .hasSize(25)
                    .doesNotHaveDuplicates();
        }

        /**
         * Inserts one extra item into a version whose authoring time is backdated while its snapshot row is
         * written now, so {@code item_created_at} and the physical {@code created_at} diverge by years.
         * <p>
         * Versioning produces this naturally: a snapshot taken today carries rows whose {@code created_at} is
         * today while the items themselves were authored earlier, so on a long-lived dataset the two clocks
         * can diverge by days. That divergence is what makes alias binding observable: a {@code created_at}
         * filter selects different items depending on whether it binds to the item's time or the row's.
         */
        private void addBackdatedItem(UUID datasetId, UUID versionId, String tag) {
            String sql = """
                    INSERT INTO dataset_item_versions
                        (id, dataset_item_id, dataset_id, dataset_version_id, data, source,
                         item_created_at, item_last_updated_at, item_created_by, item_last_updated_by,
                         created_at, last_updated_at, created_by, last_updated_by, workspace_id)
                    SELECT
                        toString(generateUUIDv4()),
                        :backdated_item_id,
                        :dataset_id,
                        :version_id,
                        map('tag', :tag),
                        'sdk',
                        toDateTime64('2020-01-01 00:00:00', 9, 'UTC'),
                        toDateTime64('2020-01-01 00:00:00', 9, 'UTC'),
                        '', '',
                        now64(9), now64(9),
                        '', '',
                        :workspace_id
                    """;

            clickHouseTemplate.nonTransaction(connection -> {
                Statement statement = connection.createStatement(sql)
                        .bind("dataset_id", datasetId.toString())
                        .bind("version_id", versionId.toString())
                        .bind("backdated_item_id", BACKDATED_ITEM_ID)
                        .bind("tag", "\"" + tag + "\"")
                        .bind("workspace_id", WORKSPACE_ID);

                return Mono.from(statement.execute());
            }).block();
        }

        @Test
        @DisplayName("A created_at filter binds to the item's authoring time, not the snapshot row's")
        void createdAtFilter__bindsToItemAuthoringTime__notTheSnapshotRow() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 3, "recent");
            var version = getLatestVersion(datasetId);

            // One extra item authored in 2020 but snapshotted into this version just now.
            addBackdatedItem(datasetId, version.id(), "backdated");

            // Cutoff sits between the two: after the backdated item's authoring time, before its row time.
            var filter = new DatasetItemFilter(DatasetItemField.CREATED_AT, Operator.GREATER_THAN, null,
                    "2021-01-01T00:00:00Z");
            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("size", 3, "filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY,
                    TEST_WORKSPACE);

            var tags = page.content().stream()
                    .map(item -> item.data().get("tag").asText())
                    .toList();

            assertThat(tags)
                    .as("no returned row may fail the filter")
                    .noneMatch(tag -> tag.contains("backdated"));

            assertThat(tags)
                    .as("""
                            The filter must bind to item_created_at, which the projection aliases. If phase 1 \
                            omits that alias the predicate binds to the snapshot row's physical created_at, so \
                            phase 1 admits the backdated item and spends the first slot of the page on it. \
                            Phase 2 re-filters correctly and drops it, leaving a SHORT page: two rows where \
                            three matching items exist. That silent truncation, not a wrong row, is the \
                            user-visible symptom.""")
                    .hasSize(3)
                    .allMatch(tag -> tag.contains("recent"));
        }

        /**
         * Every field whose filter predicate is emitted as a bare column name that also exists physically on
         * {@code dataset_item_versions}. ClickHouse binds {@code WHERE} to the {@code SELECT} alias, so each of
         * these must resolve to the item-level column, never to the snapshot row's own column.
         */
        private Stream<Arguments> aliasedFilterFields() {
            return Stream.of(
                    Arguments.of(DatasetItemField.ID, Operator.EQUAL, DIVERGENT_ITEM_ID, true,
                            "id binds to dataset_item_id"),
                    Arguments.of(DatasetItemField.ID, Operator.EQUAL, DIVERGENT_ROW_ID, false,
                            "id must not bind to the physical row id"),
                    Arguments.of(DatasetItemField.CREATED_AT, Operator.LESS_THAN, "2030-01-01T00:00:00Z", true,
                            "created_at binds to item_created_at"),
                    Arguments.of(DatasetItemField.CREATED_AT, Operator.GREATER_THAN, "2030-01-01T00:00:00Z", false,
                            "created_at must not bind to the row's created_at"),
                    Arguments.of(DatasetItemField.LAST_UPDATED_AT, Operator.LESS_THAN, "2030-01-01T00:00:00Z", true,
                            "last_updated_at binds to item_last_updated_at"),
                    Arguments.of(DatasetItemField.LAST_UPDATED_AT, Operator.GREATER_THAN, "2030-01-01T00:00:00Z",
                            false, "last_updated_at must not bind to the row's last_updated_at"),
                    Arguments.of(DatasetItemField.CREATED_BY, Operator.EQUAL, ITEM_LEVEL_USER, true,
                            "created_by binds to item_created_by"),
                    Arguments.of(DatasetItemField.CREATED_BY, Operator.EQUAL, ROW_LEVEL_USER, false,
                            "created_by must not bind to the row's created_by"),
                    Arguments.of(DatasetItemField.LAST_UPDATED_BY, Operator.EQUAL, ITEM_LEVEL_USER, true,
                            "last_updated_by binds to item_last_updated_by"),
                    Arguments.of(DatasetItemField.LAST_UPDATED_BY, Operator.EQUAL, ROW_LEVEL_USER, false,
                            "last_updated_by must not bind to the row's last_updated_by"));
        }

        /**
         * Adds one item whose item-level metadata differs from its snapshot row's metadata in every aliased
         * column, so a filter that binds to the wrong side is always observable.
         */
        private void addItemWithDivergentRowMetadata(UUID datasetId, UUID versionId) {
            String sql = """
                    INSERT INTO dataset_item_versions
                        (id, dataset_item_id, dataset_id, dataset_version_id, data, source,
                         item_created_at, item_last_updated_at, item_created_by, item_last_updated_by,
                         created_at, last_updated_at, created_by, last_updated_by, workspace_id)
                    SELECT
                        :row_id, :item_id, :dataset_id, :version_id,
                        map('tag', '"divergent"'), 'sdk',
                        toDateTime64(:item_time, 9, 'UTC'), toDateTime64(:item_time, 9, 'UTC'),
                        :item_user, :item_user,
                        toDateTime64(:row_time, 9, 'UTC'), toDateTime64(:row_time, 9, 'UTC'),
                        :row_user, :row_user,
                        :workspace_id
                    """;

            clickHouseTemplate.nonTransaction(connection -> {
                Statement statement = connection.createStatement(sql)
                        .bind("row_id", DIVERGENT_ROW_ID)
                        .bind("item_id", DIVERGENT_ITEM_ID)
                        .bind("dataset_id", datasetId.toString())
                        .bind("version_id", versionId.toString())
                        .bind("item_time", ITEM_LEVEL_TIME)
                        .bind("row_time", ROW_LEVEL_TIME)
                        .bind("item_user", ITEM_LEVEL_USER)
                        .bind("row_user", ROW_LEVEL_USER)
                        .bind("workspace_id", WORKSPACE_ID);

                return Mono.from(statement.execute());
            }).block();
        }

        @ParameterizedTest(name = "{4}")
        @MethodSource("aliasedFilterFields")
        @DisplayName("Filters bind to item-level columns, not the snapshot row's")
        void filters__bindToItemLevelColumns(DatasetItemField field, Operator operator, String value,
                boolean expectPresent, String scenario) {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 2, "recent");
            var version = getLatestVersion(datasetId);
            addItemWithDivergentRowMetadata(datasetId, version.id());

            var filter = new DatasetItemFilter(field, operator, null, value);
            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("size", 20, "filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY,
                    TEST_WORKSPACE);

            var ids = page.content().stream().map(item -> item.id().toString()).toList();

            if (expectPresent) {
                assertThat(ids).as(scenario).contains(DIVERGENT_ITEM_ID);
            } else {
                assertThat(ids).as(scenario).doesNotContain(DIVERGENT_ITEM_ID);
            }

            assertThat((long) page.content().size())
                    .as("""
                            %s: the page's total must be computed with the same filter semantics as its rows. \
                            The count query resolves the same bare column names, so if it lacks the item-level \
                            aliases the endpoint reports a total the rows cannot account for -- measured on \
                            a total the returned rows could not account for.""".formatted(scenario))
                    .isEqualTo(page.total());
        }

        @Test
        @DisplayName("Cursor pagination walks the whole version exactly once, in descending id order")
        void cursorPagination__visitsEveryItemOnce() {
            var datasetName = UUID.randomUUID().toString();
            var datasetId = createDataset(datasetName);
            createDatasetItems(datasetId, 30);

            var seen = new ArrayList<UUID>();
            UUID cursor = null;
            for (int guard = 0; guard < 10; guard++) {
                var request = DatasetItemStreamRequest.builder()
                        .datasetName(datasetName)
                        .lastRetrievedId(cursor)
                        .steamLimit(7)
                        .build();

                var batch = datasetResourceClient.streamDatasetItems(request, API_KEY, TEST_WORKSPACE);
                if (batch.isEmpty()) {
                    break;
                }
                assertThat(batch)
                        .as("each cursor batch must be ordered by id descending")
                        .isSortedAccordingTo(
                                Comparator.comparing((DatasetItem item) -> item.id().toString()).reversed());
                batch.forEach(item -> seen.add(item.id()));
                cursor = batch.getLast().id();
            }

            assertThat(seen)
                    .as("cursor pagination must not skip or repeat items across batches")
                    .hasSize(30)
                    .doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("Filtered pages are disjoint and cover exactly the matching items")
        void filteredPages__areDisjointAndComplete() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 12, "keep");
            createTaggedItems(datasetId, 8, "drop");

            var filter = new DatasetItemFilter(DatasetItemField.DATA, Operator.CONTAINS, "tag", "keep");
            var seen = new ArrayList<UUID>();
            for (int page = 1; page <= 3; page++) {
                var content = datasetResourceClient.getDatasetItems(
                        datasetId,
                        Map.of("page", page, "size", 5,
                                "filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                        API_KEY, TEST_WORKSPACE).content();
                content.forEach(item -> seen.add(item.id()));
            }

            assertThat(seen)
                    .as("paging a filtered result must visit each matching item exactly once")
                    .hasSize(12)
                    .doesNotHaveDuplicates();
        }

        @Test
        @DisplayName("A filter matching nothing returns an empty page, not the unfiltered one")
        void filterMatchingNothing__returnsEmptyPage() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 5, "keep");

            var filter = new DatasetItemFilter(DatasetItemField.DATA, Operator.CONTAINS, "tag", "no-such-tag");
            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY, TEST_WORKSPACE);

            assertThat(page.content()).isEmpty();
            assertThat(page.total()).isZero();
        }

        @Test
        @DisplayName("An offset past the end returns an empty page")
        void offsetPastTheEnd__returnsEmptyPage() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 5);

            var page = datasetResourceClient.getDatasetItems(
                    datasetId, 100, 10, DatasetVersionService.LATEST_TAG, API_KEY, TEST_WORKSPACE);

            assertThat(page.content()).isEmpty();
            assertThat(page.total()).isEqualTo(5);
        }

        @Test
        @DisplayName("truncate=true combined with a filter still returns the matching page")
        void truncateWithFilter__returnsMatchingPage() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createTaggedItems(datasetId, 6, "keep");
            createTaggedItems(datasetId, 4, "drop");

            var filter = new DatasetItemFilter(DatasetItemField.DATA, Operator.CONTAINS, "tag", "keep");
            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("size", 10, "truncate", true,
                            "filters", TestUtils.toURLEncodedQueryParam(List.of(filter))),
                    API_KEY, TEST_WORKSPACE);

            assertThat(page.content()).hasSize(6);
            assertThat(page.content())
                    .allSatisfy(item -> assertThat(item.data().get("tag").asText()).contains("keep"));
        }

        @Test
        @DisplayName("truncate=true returns the page, since truncation runs over the page not the version")
        void truncatedPage__isReturned() {
            var datasetId = createDataset(UUID.randomUUID().toString());
            createDatasetItems(datasetId, 5);

            var page = datasetResourceClient.getDatasetItems(
                    datasetId,
                    Map.of("page", 1, "size", 3, "truncate", true),
                    API_KEY,
                    TEST_WORKSPACE);

            assertThat(page.content()).hasSize(3);
            assertThat(page.total()).isEqualTo(5);
        }
    }

}
