package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Dashboard;
import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardSeedKey;
import com.comet.opik.api.DashboardType;
import com.comet.opik.api.DashboardUpdate;
import com.comet.opik.api.PinnedInsightsViews;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DashboardResourceClient;
import com.comet.opik.api.resources.utils.resources.InsightsViewResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.domain.DashboardService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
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

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class InsightsViewsResourceTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE_NAME = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockUtils.WireMockRuntime wireMock;
    private final TestDropwizardAppExtensionUtils.AppContextConfig contextConfig;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);

        contextConfig = TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .authCacheTtlInSeconds(null)
                .build();

        APP = newTestDropwizardAppExtension(contextConfig);
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private InsightsViewResourceClient insightsViewClient;
    private DashboardResourceClient dashboardResourceClient;
    private ProjectResourceClient projectResourceClient;

    @BeforeAll
    void beforeAll(ClientSupport client) {
        this.baseURI = TestUtils.getBaseUrl(client);

        ClientSupportUtils.config(client);

        this.insightsViewClient = new InsightsViewResourceClient(client, baseURI);
        this.dashboardResourceClient = new DashboardResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, podamFactory);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE_NAME, WORKSPACE_ID);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Nested
    @DisplayName("Create insights view")
    class CreateInsightsView {

        @Test
        @DisplayName("Create insights view forces INSIGHTS scope")
        void createInsightsViewForcesScope() {
            var dashboard = insightsViewClient.createPartialInsightsView()
                    .name("Insights View " + UUID.randomUUID())
                    .scope(DashboardScope.WORKSPACE) // Client sends WORKSPACE, but server should force INSIGHTS
                    .build();

            var created = insightsViewClient.createAndGet(dashboard, API_KEY, TEST_WORKSPACE_NAME);

            assertThat(created.scope()).isEqualTo(DashboardScope.INSIGHTS);
            assertThat(created.name()).isEqualTo(dashboard.name());
            assertThat(created.id()).isNotNull();
            assertThat(created.createdBy()).isEqualTo(USER);
        }

        @Test
        @DisplayName("Create insights view with default type")
        void createInsightsViewWithDefaultType() {
            var created = insightsViewClient.createAndGet(API_KEY, TEST_WORKSPACE_NAME);

            assertThat(created.scope()).isEqualTo(DashboardScope.INSIGHTS);
            assertThat(created.type()).isEqualTo(DashboardType.MULTI_PROJECT);
        }
    }

    @Nested
    @DisplayName("Find pinned insights views")
    class PinnedInsightsViewsGroup {

        private record Workspace(String name, String apiKey) {
        }

        private Workspace newWorkspace() {
            var workspace = new Workspace("test-workspace-" + UUID.randomUUID(), UUID.randomUUID().toString());
            mockTargetWorkspace(workspace.apiKey(), workspace.name(), UUID.randomUUID().toString());
            return workspace;
        }

        private UUID newProject(Workspace workspace) {
            return projectResourceClient.createProject("project-" + UUID.randomUUID(), workspace.apiKey(),
                    workspace.name());
        }

        private PinnedInsightsViews findPinned(UUID projectId, Set<UUID> ids, Workspace workspace) {
            return insightsViewClient.findPinned(projectId, ids, workspace.apiKey(), workspace.name());
        }

        @Test
        @DisplayName("The first call creates the project overview once")
        void seedsDefaultsOnce() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);

            var first = findPinned(projectId, null, workspace);
            var second = findPinned(projectId, null, workspace);

            assertThat(first.defaults()).hasSize(1);
            var seeded = first.defaults().getFirst();
            assertThat(seeded.name()).isEqualTo("Project overview");
            var stored = insightsViewClient.get(seeded.id(), workspace.apiKey(), workspace.name(),
                    HttpStatus.SC_OK);
            assertThat(stored.projectId()).isEqualTo(projectId);
            assertThat(stored.scope()).isEqualTo(DashboardScope.INSIGHTS);
            assertThat(stored.createdBy()).isEqualTo(RequestContext.SYSTEM_USER);
            assertThat(stored.lastUpdatedBy()).isEqualTo(RequestContext.SYSTEM_USER);
            assertThat(stored.config().path("sections")).hasSize(3);
            assertThat(second.defaults()).extracting(PinnedInsightsViews.View::id).containsExactly(seeded.id());
            assertThat(first.pinned()).isEmpty();
        }

        @Test
        @DisplayName("Concurrent first calls create one project overview")
        void concurrentCalls() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);

            var results = IntStream.range(0, 5)
                    .mapToObj(i -> CompletableFuture.supplyAsync(() -> findPinned(projectId, null, workspace)))
                    .toList()
                    .stream()
                    .map(CompletableFuture::join)
                    .toList();

            assertThat(results).allSatisfy(result -> assertThat(result.defaults()).hasSize(1));
            var seededId = results.getFirst().defaults().getFirst().id();
            assertThat(results).extracting(result -> result.defaults().getFirst().id()).containsOnly(seededId);
            var stored = insightsViewClient.find(workspace.apiKey(), workspace.name(), 1, 10, null, projectId, null,
                    null, HttpStatus.SC_OK);
            assertThat(stored.content()).extracting(Dashboard::id).containsExactly(seededId);
        }

        @Test
        @DisplayName("Deleting projects deletes their insights views and keeps workspace dashboards and other projects' views")
        void projectDeleteRemovesItsViews() {
            var workspace = newWorkspace();
            var deletedProject = newProject(workspace);
            var otherDeletedProject = newProject(workspace);
            var keptProject = newProject(workspace);
            var seededId = findPinned(deletedProject, null, workspace).defaults().getFirst().id();
            var otherSeededId = findPinned(otherDeletedProject, null, workspace).defaults().getFirst().id();
            var ownId = insightsViewClient.create(insightsViewClient.createPartialInsightsView()
                    .name(RandomStringUtils.secure().nextAlphanumeric(32))
                    .projectId(deletedProject)
                    .build(), workspace.apiKey(), workspace.name());
            var workspaceDashboardId = dashboardResourceClient.create(dashboardResourceClient.createPartialDashboard()
                    .projectId(deletedProject)
                    .build(), workspace.apiKey(), workspace.name());
            var keptId = findPinned(keptProject, null, workspace).defaults().getFirst().id();
            var workspaceDashboard = dashboardResourceClient.get(workspaceDashboardId, workspace.apiKey(),
                    workspace.name(), HttpStatus.SC_OK);
            var kept = insightsViewClient.get(keptId, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK);

            projectResourceClient.deleteProjectsBatch(Set.of(deletedProject, otherDeletedProject), workspace.apiKey(),
                    workspace.name());

            Awaitility.await().untilAsserted(() -> {
                insightsViewClient.get(seededId, workspace.apiKey(), workspace.name(), HttpStatus.SC_NOT_FOUND);
                insightsViewClient.get(otherSeededId, workspace.apiKey(), workspace.name(), HttpStatus.SC_NOT_FOUND);
                insightsViewClient.get(ownId, workspace.apiKey(), workspace.name(), HttpStatus.SC_NOT_FOUND);
            });
            assertThat(dashboardResourceClient.get(workspaceDashboardId, workspace.apiKey(), workspace.name(),
                    HttpStatus.SC_OK)).isEqualTo(workspaceDashboard);
            assertThat(insightsViewClient.get(keptId, workspace.apiKey(), workspace.name(), HttpStatus.SC_OK))
                    .isEqualTo(kept);
        }

        @Test
        @DisplayName("Every seeded default passes the widget checks of an update")
        void seededConfigPassesValidation() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);
            var defaults = findPinned(projectId, null, workspace).defaults();

            assertThat(defaults).hasSize(DashboardSeedKey.values().length);
            defaults.forEach(view -> {
                var seeded = insightsViewClient.get(view.id(), workspace.apiKey(), workspace.name(), HttpStatus.SC_OK);
                var updated = insightsViewClient.updateAndGet(view.id(),
                        DashboardUpdate.builder().config(seeded.config()).build(), workspace.apiKey(),
                        workspace.name());
                assertThat(updated.config()).isEqualTo(seeded.config());
            });
        }

        @Test
        @DisplayName("A deleted project overview is not created again")
        void deletedStaysDeleted() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);
            var seededId = findPinned(projectId, null, workspace).defaults().getFirst().id();

            insightsViewClient.delete(seededId, workspace.apiKey(), workspace.name());

            assertThat(findPinned(projectId, null, workspace).defaults()).isEmpty();
        }

        @Test
        @DisplayName("Pinned returns the requested views of the project and views with no project")
        void pinnedFiltersViews() {
            var workspace = newWorkspace();
            var other = newWorkspace();
            var projectId = newProject(workspace);
            var otherProjectId = newProject(workspace);
            var pinnedView = insightsViewClient.createPartialInsightsView().projectId(projectId).build();
            var pinnedId = insightsViewClient.create(pinnedView, workspace.apiKey(), workspace.name());
            var otherProjectViewId = insightsViewClient.create(
                    insightsViewClient.createPartialInsightsView().projectId(otherProjectId).build(),
                    workspace.apiKey(), workspace.name());
            var otherWorkspaceViewId = insightsViewClient.create(other.apiKey(), other.name());
            var legacyView = insightsViewClient.createPartialInsightsView().projectId(null).build();
            var legacyViewId = insightsViewClient.create(legacyView, workspace.apiKey(), workspace.name());
            var workspaceDashboardId = dashboardResourceClient.create(workspace.apiKey(), workspace.name());

            var result = findPinned(projectId,
                    Set.of(pinnedId, otherProjectViewId, otherWorkspaceViewId, legacyViewId, workspaceDashboardId,
                            UUID.randomUUID()),
                    workspace);

            assertThat(result.pinned()).containsExactlyInAnyOrder(
                    new PinnedInsightsViews.View(pinnedId, pinnedView.name()),
                    new PinnedInsightsViews.View(legacyViewId, legacyView.name()));
            assertThat(result.defaults()).extracting(PinnedInsightsViews.View::name)
                    .containsExactly("Project overview");
        }

        @Test
        @DisplayName("Each project gets its own project overview")
        void eachProjectSeparately() {
            var workspace = newWorkspace();
            var first = findPinned(newProject(workspace), null, workspace).defaults();
            var second = findPinned(newProject(workspace), null, workspace).defaults();

            assertThat(first).hasSize(1);
            assertThat(second).hasSize(1);
            assertThat(first.getFirst().id()).isNotEqualTo(second.getFirst().id());
        }

        @Test
        @DisplayName("A project of another workspace returns not found")
        void otherWorkspaceProject() {
            var workspace = newWorkspace();
            var otherProjectId = newProject(newWorkspace());

            try (var response = insightsViewClient.callFindPinned(otherProjectId, null, workspace.apiKey(),
                    workspace.name())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("Treats a blank ids list as no ids")
        void blankIds() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);

            try (var response = insightsViewClient.callFindPinned(projectId, " ", workspace.apiKey(),
                    workspace.name())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
                var body = response.readEntity(PinnedInsightsViews.class);
                assertThat(body.pinned()).isEmpty();
                assertThat(body.defaults()).hasSize(1);
            }
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Rejects a missing project or a malformed or too long ids list")
        void rejectsBadRequests(boolean withProject, String ids) {
            var workspace = newWorkspace();
            var projectId = withProject ? newProject(workspace) : null;

            try (var response = insightsViewClient.callFindPinned(projectId, ids, workspace.apiKey(),
                    workspace.name())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }
        }

        @Test
        @DisplayName("Names insights_view_ids in the error for a malformed ids list")
        void namesIdsParam() {
            var workspace = newWorkspace();
            var projectId = newProject(workspace);

            try (var response = insightsViewClient.callFindPinned(projectId, "not-json", workspace.apiKey(),
                    workspace.name())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(ErrorMessage.class).getMessage())
                        .isEqualTo("Invalid query param insights_view_ids 'not-json'");
            }
        }

        static Stream<Arguments> rejectsBadRequests() {
            return Stream.of(
                    Arguments.of(false, null),
                    Arguments.of(true, "not-json"),
                    Arguments.of(true, "[\"not-a-uuid\"]"),
                    Arguments.of(true, JsonUtils.writeValueAsString(IntStream.rangeClosed(0,
                            DashboardService.FIND_IDS_MAX_SIZE).mapToObj(i -> UUID.randomUUID()).toList())));
        }
    }

    @Nested
    @DisplayName("Get insights view")
    class GetInsightsView {

        @Test
        @DisplayName("Get insights view by id")
        void getInsightsViewById() {
            var id = insightsViewClient.create(API_KEY, TEST_WORKSPACE_NAME);

            var view = insightsViewClient.get(id, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_OK);

            assertThat(view).isNotNull();
            assertThat(view.id()).isEqualTo(id);
            assertThat(view.scope()).isEqualTo(DashboardScope.INSIGHTS);
        }

        @Test
        @DisplayName("Get insights view returns 404 for dashboard-scoped entity")
        void getInsightsViewReturns404ForDashboard() {
            // Create a WORKSPACE-scoped dashboard via the dashboard endpoint
            var dashboardId = dashboardResourceClient.create(API_KEY, TEST_WORKSPACE_NAME);

            // Try to get it via insights endpoint - should return 404
            insightsViewClient.get(dashboardId, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("Find insights views")
    class FindInsightsViews {

        @Test
        @DisplayName("Find insights views only returns INSIGHTS scope")
        void findInsightsViewsOnlyReturnsInsightsScope() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create via insights endpoint
            insightsViewClient.create(apiKey, workspaceName);
            insightsViewClient.create(apiKey, workspaceName);

            // Create via dashboard endpoint (WORKSPACE scope)
            dashboardResourceClient.create(apiKey, workspaceName);

            var page = insightsViewClient.find(apiKey, workspaceName, 1, 10, null, HttpStatus.SC_OK);

            // Should only see the 2 insights views, not the dashboard
            assertThat(page.total()).isEqualTo(2);
            assertThat(page.content()).hasSize(2);
            page.content().forEach(d -> assertThat(d.scope()).isEqualTo(DashboardScope.INSIGHTS));
        }

        @Test
        @DisplayName("Find insights views by ids returns only the requested views of the insights scope")
        void findInsightsViewsByIds() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var viewId = insightsViewClient.create(apiKey, workspaceName);
            insightsViewClient.create(apiKey, workspaceName);
            var dashboardId = dashboardResourceClient.create(apiKey, workspaceName);

            var expected = insightsViewClient.get(viewId, apiKey, workspaceName, HttpStatus.SC_OK);

            var page = insightsViewClient.find(apiKey, workspaceName, 1, 10, null, null,
                    Set.of(viewId, dashboardId), null, null, HttpStatus.SC_OK);

            assertThat(page.total()).isEqualTo(1);
            assertThat(page.content()).usingRecursiveComparison().isEqualTo(List.of(expected));
        }

        @Test
        @DisplayName("Find insights views by an empty ids list returns no views")
        void findInsightsViewsByEmptyIds() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            insightsViewClient.create(apiKey, workspaceName);

            var page = insightsViewClient.find(apiKey, workspaceName, 1, 10, null, null, Set.of(), null, null,
                    HttpStatus.SC_OK);

            assertThat(page.total()).isZero();
            assertThat(page.content()).isEmpty();
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Find insights views rejects a malformed or too long ids list")
        void findInsightsViewsByInvalidIds(String idsQueryParam) {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            assertThat(insightsViewClient.callFindWithIds(apiKey, workspaceName, idsQueryParam))
                    .isEqualTo(HttpStatus.SC_BAD_REQUEST);
        }

        static Stream<String> findInsightsViewsByInvalidIds() {
            return Stream.of(
                    "not-json",
                    "[\"not-a-uuid\"]",
                    JsonUtils.writeValueAsString(IntStream.rangeClosed(0, DashboardService.FIND_IDS_MAX_SIZE)
                            .mapToObj(i -> UUID.randomUUID())
                            .toList()));
        }

        @Test
        @DisplayName("Find insights views by project excludes other projects and keeps unassigned views")
        void findInsightsViewsByProject() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var projectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), apiKey, workspaceName);
            var otherProjectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), apiKey,
                    workspaceName);

            var projectViewId = insightsViewClient.create(
                    insightsViewClient.createPartialInsightsView().projectId(projectId).build(), apiKey, workspaceName);
            insightsViewClient.create(
                    insightsViewClient.createPartialInsightsView().projectId(otherProjectId).build(), apiKey,
                    workspaceName);

            // Legacy views have no project and stay visible in every project
            var unassignedViewId = insightsViewClient.create(apiKey, workspaceName);

            var page = insightsViewClient.find(apiKey, workspaceName, 1, 10, null, projectId, null, null,
                    HttpStatus.SC_OK);

            assertThat(page.total()).isEqualTo(2);
            assertThat(page.content()).extracting(Dashboard::id)
                    .containsExactlyInAnyOrder(projectViewId, unassignedViewId);
        }
    }

    @Nested
    @DisplayName("Update insights view")
    class UpdateInsightsView {

        @Test
        @DisplayName("Update insights view name")
        void updateInsightsViewName() {
            var id = insightsViewClient.create(API_KEY, TEST_WORKSPACE_NAME);

            var update = DashboardUpdate.builder()
                    .name("Updated Name " + UUID.randomUUID())
                    .build();

            var updated = insightsViewClient.updateAndGet(id, update, API_KEY, TEST_WORKSPACE_NAME);

            assertThat(updated.name()).isEqualTo(update.name());
            assertThat(updated.scope()).isEqualTo(DashboardScope.INSIGHTS);
        }

        @Test
        @DisplayName("Update insights view returns 404 for dashboard-scoped entity")
        void updateInsightsViewReturns404ForDashboard() {
            var dashboardId = dashboardResourceClient.create(API_KEY, TEST_WORKSPACE_NAME);

            var update = DashboardUpdate.builder()
                    .name("Should Fail " + UUID.randomUUID())
                    .build();

            try (var response = insightsViewClient.callUpdate(dashboardId, update, API_KEY, TEST_WORKSPACE_NAME)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }
    }

    @Nested
    @DisplayName("Delete insights view")
    class DeleteInsightsView {

        @Test
        @DisplayName("Delete insights view")
        void deleteInsightsView() {
            var id = insightsViewClient.create(API_KEY, TEST_WORKSPACE_NAME);

            insightsViewClient.delete(id, API_KEY, TEST_WORKSPACE_NAME);

            // Verify it's gone
            insightsViewClient.get(id, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("Batch delete insights views")
        void batchDeleteInsightsViews() {
            var id1 = insightsViewClient.create(API_KEY, TEST_WORKSPACE_NAME);
            var id2 = insightsViewClient.create(API_KEY, TEST_WORKSPACE_NAME);

            insightsViewClient.batchDelete(Set.of(id1, id2), API_KEY, TEST_WORKSPACE_NAME);

            insightsViewClient.get(id1, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_NOT_FOUND);
            insightsViewClient.get(id2, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("Delete insights view does not affect dashboard-scoped entity")
        void deleteInsightsViewDoesNotAffectDashboard() {
            var dashboardId = dashboardResourceClient.create(API_KEY, TEST_WORKSPACE_NAME);

            // Try to delete it via insights endpoint - should silently do nothing (delete returns 204 even if 0 rows)
            insightsViewClient.delete(dashboardId, API_KEY, TEST_WORKSPACE_NAME);

            // Dashboard should still exist
            dashboardResourceClient.get(dashboardId, API_KEY, TEST_WORKSPACE_NAME, HttpStatus.SC_OK);
        }
    }

    @Nested
    @DisplayName("Required permissions")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RequiredPermissionsTest {

        @ParameterizedTest(name = "{0} requires {1}")
        @MethodSource
        @DisplayName("Insights view endpoints return 403 when the permission is denied")
        void insightsViewEndpointsRequirePermission(String endpoint, WorkspaceUserPermission permission,
                BiConsumer<String, String> call) {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    permission.getValue());

            call.accept(apiKey, workspaceName);
        }

        Stream<Arguments> insightsViewEndpointsRequirePermission() {
            return Stream.of(
                    Arguments.of("create", WorkspaceUserPermission.DASHBOARD_CREATE,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> {
                                var view = insightsViewClient.createPartialInsightsView().build();
                                try (var response = insightsViewClient.callCreate(view, apiKey, workspaceName)) {
                                    assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
                                }
                            }),
                    Arguments.of("get by id", WorkspaceUserPermission.DASHBOARD_VIEW,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> insightsViewClient
                                    .get(UUID.randomUUID(), apiKey, workspaceName, HttpStatus.SC_FORBIDDEN)),
                    Arguments.of("find", WorkspaceUserPermission.DASHBOARD_VIEW,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> insightsViewClient
                                    .find(apiKey, workspaceName, 1, 10, null, HttpStatus.SC_FORBIDDEN)),
                    Arguments.of("update", WorkspaceUserPermission.DASHBOARD_EDIT,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> insightsViewClient.update(
                                    UUID.randomUUID(), DashboardUpdate.builder().name("Denied").build(), apiKey,
                                    workspaceName, HttpStatus.SC_FORBIDDEN)),
                    Arguments.of("delete", WorkspaceUserPermission.DASHBOARD_DELETE,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> insightsViewClient
                                    .delete(UUID.randomUUID(), apiKey, workspaceName, HttpStatus.SC_FORBIDDEN)),
                    Arguments.of("delete batch", WorkspaceUserPermission.DASHBOARD_DELETE,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> insightsViewClient.batchDelete(
                                    Set.of(UUID.randomUUID()), apiKey, workspaceName, HttpStatus.SC_FORBIDDEN)),
                    Arguments.of("find pinned", WorkspaceUserPermission.DASHBOARD_VIEW,
                            (BiConsumer<String, String>) (apiKey, workspaceName) -> {
                                try (var response = insightsViewClient.callFindPinned(UUID.randomUUID(), null,
                                        apiKey, workspaceName)) {
                                    assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
                                }
                            }));
        }
    }
}
