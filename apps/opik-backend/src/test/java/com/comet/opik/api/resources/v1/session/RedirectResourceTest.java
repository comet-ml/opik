package com.comet.opik.api.resources.v1.session;

import com.comet.opik.api.Dataset;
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
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.RedirectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.podam.PodamFactoryUtils;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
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
import uk.co.jemos.podam.api.PodamFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.unauthorized;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Redirect Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class RedirectResourceTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = UUID.randomUUID().toString();
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String OTHER_WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String OTHER_WORKSPACE_NAME = UUID.randomUUID().toString();
    private static final String OTHER_API_KEY = UUID.randomUUID().toString();
    /** A session whose user belongs to {@link #WORKSPACE_NAME}. */
    private static final String MEMBER_SESSION = UUID.randomUUID().toString();
    /** A session whose user belongs to {@link #OTHER_WORKSPACE_NAME}. */
    private static final String OTHER_WORKSPACE_SESSION = UUID.randomUUID().toString();
    private static final String DATASET_REDIRECT_URL = "%s/%s/datasets/%s/items";
    private static final String EXPERIMENT_REDIRECT_URL = "%s/%s/experiments/%s/compare?experiments=%s";
    private static final String OPTIMIZATION_REDIRECT_URL = "%s/%s/optimizations/%s/compare?optimizations=%s";
    private static final String WORKSPACE_LISTS_PATH = "/workspaces(/lite)?";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, CLICKHOUSE_CONTAINER, MYSQL, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                MYSQL.getJdbcUrl(), databaseAnalyticsFactory, wireMock.runtimeInfo(), REDIS.getRedisURI());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private RedirectResourceClient redirectResourceClient;
    private TraceResourceClient traceResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private ProjectResourceClient projectResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client) {

        var baseURI = TestUtils.getBaseUrl(client);
        this.redirectResourceClient = new RedirectResourceClient(client);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.datasetResourceClient = new DatasetResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, factory);

        ClientSupportUtils.config(client);
    }

    @BeforeEach
    void setUp() {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), OTHER_API_KEY, OTHER_WORKSPACE_NAME, OTHER_WORKSPACE_ID,
                USER);

        // Any other session is unknown to the react service.
        wireMock.server().stubFor(get(urlPathMatching(WORKSPACE_LISTS_PATH)).atPriority(10).willReturn(unauthorized()));
        mockSessionWorkspaces(MEMBER_SESSION, Map.of(WORKSPACE_ID, WORKSPACE_NAME));
        mockSessionWorkspaces(OTHER_WORKSPACE_SESSION, Map.of(OTHER_WORKSPACE_ID, OTHER_WORKSPACE_NAME));
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private void mockSessionWorkspaces(String sessionToken, Map<String, String> workspaceNamesById) {
        AuthTestUtils.mockSessionWorkspaces(wireMock.server(), sessionToken, workspaceNamesById);
    }

    enum Endpoint {
        PROJECTS,
        DATASETS,
        EXPERIMENTS,
        OPTIMIZATIONS
    }

    /** The Location of one redirect, and the part of it after the workspace segment that the request should get. */
    private record Redirect(String location, String expectedSuffix) {
    }

    /** Creates the entity an endpoint resolves in {@link #WORKSPACE_NAME}, then requests its redirect. */
    private Redirect redirect(Endpoint endpoint, String sessionToken, String workspaceName, String path,
            int expectedStatus) {
        if (endpoint == Endpoint.PROJECTS) {
            var trace = factory.manufacturePojo(Trace.class);
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
            trace = traceResourceClient.getById(trace.id(), WORKSPACE_NAME, API_KEY);
            var location = redirectResourceClient.projectsRedirect(trace.id(), sessionToken, workspaceName, path,
                    expectedStatus);
            return new Redirect(location, "/projects/%s/traces?tab=logs&logsType=traces&trace=%s"
                    .formatted(trace.projectId(), trace.id()));
        }

        var datasetId = datasetResourceClient.createDataset(buildDataset(), API_KEY, WORKSPACE_NAME);
        var entityId = UUID.randomUUID();
        var entityIdEncoded = URLEncoder.encode("[\"%s\"]".formatted(entityId), StandardCharsets.UTF_8);
        return switch (endpoint) {
            case DATASETS -> new Redirect(
                    redirectResourceClient.datasetsRedirect(datasetId, sessionToken, workspaceName, path,
                            expectedStatus),
                    "/datasets/%s/items".formatted(datasetId));
            case EXPERIMENTS -> new Redirect(
                    redirectResourceClient.experimentsRedirect(datasetId, entityId, sessionToken, workspaceName,
                            path, expectedStatus),
                    "/experiments/%s/compare?experiments=%s".formatted(datasetId, entityIdEncoded));
            case OPTIMIZATIONS -> new Redirect(
                    redirectResourceClient.optimizationsRedirect(datasetId, entityId, sessionToken, workspaceName,
                            path, expectedStatus),
                    "/optimizations/%s/compare?optimizations=%s".formatted(datasetId, entityIdEncoded));
            case PROJECTS -> throw new IllegalStateException();
        };
    }

    /** Requests the redirect of an item in {@link #WORKSPACE_NAME} and asserts that it lands in that workspace. */
    private void assertRedirectsToItemsWorkspace(Endpoint endpoint, String sessionToken, String linkWorkspaceName) {
        var redirect = redirect(endpoint, sessionToken, linkWorkspaceName, getBaseUrlEncoded(), 303);

        assertThat(redirect.location())
                .isEqualTo(frontendBasePath() + "/" + WORKSPACE_NAME + redirect.expectedSuffix());
    }

    private static String newSessionToken() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }

    /** Requests the redirect of a random id. */
    private void redirectUnknownId(Endpoint endpoint, String sessionToken, int expectedStatus) {
        var id = UUID.randomUUID();
        var path = getBaseUrlEncoded();
        switch (endpoint) {
            case PROJECTS -> redirectResourceClient.projectsRedirect(id, sessionToken, null, path, expectedStatus);
            case DATASETS -> redirectResourceClient.datasetsRedirect(id, sessionToken, null, path, expectedStatus);
            case EXPERIMENTS -> redirectResourceClient.experimentsRedirect(id, UUID.randomUUID(), sessionToken, null,
                    path, expectedStatus);
            case OPTIMIZATIONS -> redirectResourceClient.optimizationsRedirect(id, UUID.randomUUID(), sessionToken,
                    null, path, expectedStatus);
        }
    }

    @Nested
    @DisplayName("Session:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Session {

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("without a session cookie, return forbidden")
        void redirect__whenNoSessionCookie__thenForbidden(Endpoint endpoint) {
            redirect(endpoint, null, null, getBaseUrlEncoded(), 403);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("with an expired session, return forbidden")
        void redirect__whenSessionIsExpired__thenForbidden(Endpoint endpoint) {
            redirect(endpoint, UUID.randomUUID().toString(), null, getBaseUrlEncoded(), 403);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("when the item is in another workspace of the user's organization, return not found")
        void redirect__whenItemIsInAnotherWorkspace__thenNotFound(Endpoint endpoint) {
            redirect(endpoint, OTHER_WORKSPACE_SESSION, null, getBaseUrlEncoded(), 404);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("when the item does not exist, return not found")
        void redirect__whenIdIsUnknown__thenNotFound(Endpoint endpoint) {
            redirectUnknownId(endpoint, MEMBER_SESSION, 404);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("when the item is in an AI spend workspace, return not found")
        void redirect__whenWorkspaceIsAiSpend__thenNotFound(Endpoint endpoint) {
            var sessionToken = UUID.randomUUID().toString();
            mockSessionWorkspaces(sessionToken, Map.of(WORKSPACE_ID, "__ai_spend_" + UUID.randomUUID() + "__"));

            redirect(endpoint, sessionToken, null, getBaseUrlEncoded(), 404);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("when the user has several workspaces, the redirect goes to the item's, not the first")
        void redirect__whenUserHasSeveralWorkspaces__thenRedirectToItemsWorkspace(Endpoint endpoint) {
            var sessionToken = newSessionToken();
            var workspaceNamesById = new LinkedHashMap<String, String>();
            workspaceNamesById.put(OTHER_WORKSPACE_ID, OTHER_WORKSPACE_NAME);
            workspaceNamesById.put(ID_GENERATOR.generateId().toString(),
                    RandomStringUtils.secure().nextAlphanumeric(32));
            workspaceNamesById.put(WORKSPACE_ID, WORKSPACE_NAME);
            mockSessionWorkspaces(sessionToken, workspaceNamesById);

            assertRedirectsToItemsWorkspace(endpoint, sessionToken, null);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("when the user administers the item's workspace without having joined it, redirect to it")
        void redirect__whenUserAdministersWorkspaceWithoutJoiningIt__thenRedirectToItemsWorkspace(Endpoint endpoint) {
            var sessionToken = newSessionToken();
            var accessibleWorkspaceNamesById = new LinkedHashMap<String, String>();
            accessibleWorkspaceNamesById.put(OTHER_WORKSPACE_ID, OTHER_WORKSPACE_NAME);
            accessibleWorkspaceNamesById.put(WORKSPACE_ID, WORKSPACE_NAME);
            AuthTestUtils.mockSessionWorkspaces(wireMock.server(), sessionToken,
                    Map.of(OTHER_WORKSPACE_ID, OTHER_WORKSPACE_NAME), accessibleWorkspaceNamesById);

            assertRedirectsToItemsWorkspace(endpoint, sessionToken, null);
        }

        static Stream<Arguments> endpointsAndMissingLiteListStatuses() {
            return Arrays.stream(Endpoint.values())
                    .flatMap(endpoint -> Stream.of(arguments(endpoint, 404), arguments(endpoint, 405)));
        }

        @ParameterizedTest
        @MethodSource("endpointsAndMissingLiteListStatuses")
        @DisplayName("when the react service has no lite workspace list, resolve in the workspaces the user joined")
        void redirect__whenLiteListIsMissing__thenUseJoinedWorkspaces(Endpoint endpoint, int liteListStatus) {
            var sessionToken = newSessionToken();
            AuthTestUtils.mockSessionWorkspacesWithoutLiteList(wireMock.server(), sessionToken,
                    Map.of(WORKSPACE_ID, WORKSPACE_NAME), liteListStatus);

            assertRedirectsToItemsWorkspace(endpoint, sessionToken, null);
        }

        @ParameterizedTest
        @EnumSource(Endpoint.class)
        @DisplayName("the redirect goes to the item's workspace, whatever workspace name the link carries")
        void redirect__whenWorkspaceNameDiffers__thenRedirectToItemsWorkspace(Endpoint endpoint) {
            assertRedirectsToItemsWorkspace(endpoint, MEMBER_SESSION, OTHER_WORKSPACE_NAME);
        }
    }

    @Test
    @DisplayName("Create project redirect URL")
    void projectRedirectTest() {
        var trace = factory.manufacturePojo(Trace.class);
        traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
        trace = traceResourceClient.getById(trace.id(), WORKSPACE_NAME, API_KEY);

        var redirectURL = redirectResourceClient.projectsRedirect(trace.id(), MEMBER_SESSION, null,
                getBaseUrlEncoded(), 303);

        assertThat(redirectURL).isEqualTo(redirectResourceClient.expectedProjectRedirectUrl(
                wireMock.runtimeInfo().getHttpBaseUrl(), WORKSPACE_NAME, trace.projectId(), trace.id()));
    }

    @Test
    @DisplayName("when a trace id exists in two projects, then redirect to the project with the highest project id")
    void projectRedirect__whenTraceIdExistsInTwoProjects__thenRedirectToHighestProjectId() {
        var projectNames = List.of(
                "project-" + RandomStringUtils.secure().nextAlphanumeric(32),
                "project-" + RandomStringUtils.secure().nextAlphanumeric(32));
        var projectIds = projectNames.stream()
                .map(name -> projectResourceClient.createProject(name, API_KEY, WORKSPACE_NAME))
                .toList();
        var trace = factory.manufacturePojo(Trace.class);
        projectNames.forEach(name -> traceResourceClient.batchCreateTraces(
                List.of(trace.toBuilder().projectName(name).build()), API_KEY, WORKSPACE_NAME));

        // ClickHouse compares project_id as a string, so the larger UUID string wins.
        var expectedProjectId = projectIds.stream().max(Comparator.comparing(UUID::toString)).orElseThrow();
        var redirectURL = redirectResourceClient.projectsRedirect(trace.id(), MEMBER_SESSION, null,
                getBaseUrlEncoded(), 303);

        assertThat(redirectURL).isEqualTo(redirectResourceClient.expectedProjectRedirectUrl(
                wireMock.runtimeInfo().getHttpBaseUrl(), WORKSPACE_NAME, expectedProjectId, trace.id()));
    }

    @Test
    @DisplayName("when the same trace id exists in two workspaces, then redirect to the user's workspace")
    void projectRedirect__whenTraceIdExistsInTwoWorkspaces__thenRedirectToUsersWorkspace() {
        var trace = factory.manufacturePojo(Trace.class);
        traceResourceClient.createTrace(trace, OTHER_API_KEY, OTHER_WORKSPACE_NAME);
        traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
        var membersTrace = traceResourceClient.getById(trace.id(), WORKSPACE_NAME, API_KEY);

        var redirectURL = redirectResourceClient.projectsRedirect(trace.id(), MEMBER_SESSION, null,
                getBaseUrlEncoded(), 303);

        assertThat(redirectURL).isEqualTo(redirectResourceClient.expectedProjectRedirectUrl(
                wireMock.runtimeInfo().getHttpBaseUrl(), WORKSPACE_NAME, membersTrace.projectId(), trace.id()));
    }

    @Test
    @DisplayName("Create dataset redirect URL")
    void datasetsRedirectTest() {
        var datasetId = datasetResourceClient.createDataset(buildDataset(), API_KEY, WORKSPACE_NAME);

        var redirectURL = redirectResourceClient.datasetsRedirect(datasetId, MEMBER_SESSION, null,
                getBaseUrlEncoded(), 303);

        assertThat(redirectURL).isEqualTo(DATASET_REDIRECT_URL.formatted(frontendBasePath(), WORKSPACE_NAME,
                datasetId));
    }

    @Test
    @DisplayName("Create experiment redirect URL")
    void experimentsRedirectTest() {
        var datasetId = datasetResourceClient.createDataset(buildDataset(), API_KEY, WORKSPACE_NAME);
        var experimentId = UUID.randomUUID();

        var redirectURL = redirectResourceClient.experimentsRedirect(datasetId, experimentId, MEMBER_SESSION, null,
                getBaseUrlEncoded(), 303);

        var experimentIdEncoded = URLEncoder.encode("[\"%s\"]".formatted(experimentId), StandardCharsets.UTF_8);
        assertThat(redirectURL).isEqualTo(EXPERIMENT_REDIRECT_URL.formatted(frontendBasePath(), WORKSPACE_NAME,
                datasetId, experimentIdEncoded));
    }

    @Test
    @DisplayName("Create optimization redirect URL")
    void optimizationsRedirectTest() {
        var datasetId = datasetResourceClient.createDataset(buildDataset(), API_KEY, WORKSPACE_NAME);
        var optimizationId = UUID.randomUUID();

        var redirectURL = redirectResourceClient.optimizationsRedirect(datasetId, optimizationId, MEMBER_SESSION,
                null, getBaseUrlEncoded(), 303);

        var optimizationIdEncoded = URLEncoder.encode("[\"%s\"]".formatted(optimizationId), StandardCharsets.UTF_8);
        assertThat(redirectURL).isEqualTo(OPTIMIZATION_REDIRECT_URL.formatted(frontendBasePath(), WORKSPACE_NAME,
                datasetId, optimizationIdEncoded));
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(factory);
    }

    private static String encodedOpikUrl(String opikUrl) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(opikUrl.getBytes(StandardCharsets.UTF_8));
    }

    Stream<Arguments> opikUrls() {
        return Arrays.stream(Endpoint.values()).flatMap(endpoint -> Stream.of(
                arguments(endpoint, "http://localhost:5173/api", ""),
                arguments(endpoint, "http://localhost:5173/api/", ""),
                arguments(endpoint, "https://www.example.com/opik/api", "/opik"),
                arguments(endpoint, "https://other.example.com/api", ""),
                arguments(endpoint, "//other.example.com/opik/api", "/opik"),
                arguments(endpoint, "https://api.example.com/api", ""),
                arguments(endpoint, "https://www.example.com/a/b/api/", "/a/b")));
    }

    @ParameterizedTest
    @MethodSource("opikUrls")
    @DisplayName("Redirect goes to the frontend base path on the host the link was opened on")
    void redirectKeepsOnlyTheFrontendBasePath(Endpoint endpoint, String opikUrl, String expectedBasePath) {
        var redirect = redirect(endpoint, MEMBER_SESSION, null, encodedOpikUrl(opikUrl), 303);

        assertThat(redirect.location())
                .isEqualTo(expectedBasePath + "/" + WORKSPACE_NAME + redirect.expectedSuffix());
    }

    Stream<Arguments> unexpectedOpikUrls() {
        return Arrays.stream(Endpoint.values()).flatMap(endpoint -> Stream.of(
                arguments(endpoint, "https://www.example.com"),
                arguments(endpoint, "https://www.example.com/apis"),
                arguments(endpoint, "https://www.example.com//other.example.com/api"),
                arguments(endpoint, "https://www.example.com/../api"),
                arguments(endpoint, "https://www.example.com/a\\b/api"),
                arguments(endpoint, "https://www.example.com/a@b/api")));
    }

    @ParameterizedTest
    @MethodSource("unexpectedOpikUrls")
    @DisplayName("Redirect rejects an Opik URL without a plain frontend base path")
    void redirectRejectsUnexpectedOpikUrl(Endpoint endpoint, String opikUrl) {
        redirect(endpoint, MEMBER_SESSION, null, encodedOpikUrl(opikUrl), 400);
    }

    Stream<Arguments> workspaceNames() {
        return Arrays.stream(Endpoint.values()).flatMap(endpoint -> Stream.of(
                arguments(endpoint, "a/b", "a%2Fb"),
                arguments(endpoint, "//other.example.com", "%2F%2Fother.example.com"),
                arguments(endpoint, "a b", "a%20b")));
    }

    @ParameterizedTest
    @MethodSource("workspaceNames")
    @DisplayName("Redirect keeps the workspace name inside one path segment")
    void redirectEncodesWorkspaceName(Endpoint endpoint, String workspaceName, String expectedSegment) {
        var sessionToken = UUID.randomUUID().toString();
        mockSessionWorkspaces(sessionToken, Map.of(WORKSPACE_ID, workspaceName));

        var redirect = redirect(endpoint, sessionToken, null, getBaseUrlEncoded(), 303);

        assertThat(redirect.location()).isEqualTo("/" + expectedSegment + redirect.expectedSuffix());
    }

    private String frontendBasePath() {
        return URI.create(wireMock.runtimeInfo().getHttpBaseUrl()).getRawPath();
    }

    private String getBaseUrlEncoded() {
        return redirectResourceClient.encodedBackendPath(wireMock.runtimeInfo().getHttpBaseUrl());
    }
}
