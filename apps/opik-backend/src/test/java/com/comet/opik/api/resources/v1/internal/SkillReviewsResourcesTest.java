package com.comet.opik.api.resources.v1.internal;

import com.clickhouse.client.api.Client;
import com.comet.opik.api.AnalyticsQueryRequest;
import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.domain.CipxSkillFlagsDAO;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/** Skill reviews' two internal routes: the Cost Intelligence query route and the cost-api forwarding routes. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Skill reviews internal resources")
class SkillReviewsResourcesTest {

    private static final String USER = UUID.randomUUID().toString();
    private static final String SKILLS = "/v1/private/ai-spend/skills";
    private static final String INTERNAL_PATH = "/v1/internal/(analytics-queries|cost-intelligence)(/.*)?";

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);
    }

    private TestDropwizardAppExtension newApp(boolean skillReviewsEnabled) {
        return TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        DATABASE_NAME))
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(redis.getRedisURI())
                .customConfigs(List.of(
                        new CustomConfig("serviceToggles.ollieEnabled", "true"),
                        new CustomConfig("serviceToggles.skillReviewsEnabled", String.valueOf(skillReviewsEnabled)),
                        new CustomConfig("cipxTokenValidation.url", wireMock.runtimeInfo().getHttpBaseUrl())))
                .build());
    }

    private void mockWorkspace(String apiKey, String workspaceName, String workspaceId) {
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .withRequestBody(matchingJsonPath("$.path", matching(INTERNAL_PATH)))
                .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, workspaceId, workspaceName, null))));
    }

    private static String aiSpendName() {
        return "__ai_spend_%s__".formatted(UUID.randomUUID());
    }

    private Response query(ClientSupport client, UUID projectId, String sql, String apiKey, String workspaceName) {
        return client.target("%s/v1/internal/analytics-queries/cost-intelligence/projects/%s"
                .formatted(TestUtils.getBaseUrl(client), projectId))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.entity(AnalyticsQueryRequest.builder().query(sql).build(),
                        MediaType.APPLICATION_JSON_TYPE));
    }

    private Response skills(ClientSupport client, String path, String body, String apiKey, String workspaceName) {
        var request = client.target(TestUtils.getBaseUrl(client) + "/v1/internal/cost-intelligence/skills" + path)
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName);
        return body == null
                ? request.get()
                : request.post(Entity.json(com.comet.opik.utils.JsonUtils.getJsonNodeFromString(body)));
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class Enabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(true);

        private static final String FLAGS_QUERY = "SELECT toJSONString(map('skill', skill, 'workspace_id', workspace_id, 'project_id', toString(project_id))) AS result FROM cipx_session_skill_flags ORDER BY skill";

        private final String keyA = UUID.randomUUID().toString();
        private final String nameA = aiSpendName();
        private final String idA = UUID.randomUUID().toString();
        private final String keyB = UUID.randomUUID().toString();
        private final String nameB = aiSpendName();
        private final String idB = UUID.randomUUID().toString();
        private final UUID projectA = UUID.randomUUID();
        private final UUID projectB = UUID.randomUUID();
        private Client admin;
        private ClientSupport client;

        @BeforeAll
        void setUp(ClientSupport client) throws Exception {
            this.client = client;
            ClientSupportUtils.config(client);
            mockWorkspace(keyA, nameA, idA);
            mockWorkspace(keyB, nameB, idB);
            admin = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME).buildClient();
            admin.execute(
                    """
                            CREATE TABLE IF NOT EXISTS opik.cipx_session_skill_flags ON CLUSTER '{cluster}'
                            (
                                workspace_id String, project_id FixedString(36), skill String,
                                flag LowCardinality(String), session_id String, turn UInt32, trace_id FixedString(36),
                                pass_version UInt16, analyzed_at DateTime64(6, 'UTC') DEFAULT now64(6), is_deleted UInt8 DEFAULT 0
                            )
                            ENGINE = ReplicatedReplacingMergeTree('/clickhouse/tables/{shard}/opik/cipx_session_skill_flags',
                                '{replica}', analyzed_at, is_deleted)
                            ORDER BY (workspace_id, project_id, skill, flag, session_id, turn)
                            """)
                    .get();
            insertFlag(idA, projectA, "skill-a", "2026-06-13 10:00:00", 0);
            insertFlag(idB, projectB, "skill-b", "2026-06-13 11:00:00", 0);
            // Outside the window, and deleted: neither may be listed by the sweep.
            insertFlag("ws-old", projectA, "skill-old", "2026-06-10 10:00:00", 0);
            insertFlag("ws-deleted", projectA, "skill-del", "2026-06-13 12:00:00", 1);
            // A live row and a later deletion of the same key, both in the window: only FINAL hides the pair.
            insertFlag("ws-gone", projectA, "skill-gone", "2026-06-13 10:00:00", 0);
            insertFlag("ws-gone", projectA, "skill-gone", "2026-06-13 12:00:00", 1);
        }

        private void insertFlag(String workspaceId, UUID projectId, String skill, String analyzedAt, int deleted)
                throws Exception {
            admin.execute("""
                    INSERT INTO opik.cipx_session_skill_flags (workspace_id, project_id, skill, flag, session_id, turn,
                        trace_id, pass_version, analyzed_at, is_deleted)
                    VALUES ('%s', '%s', '%s', 'workaround', 's1', 1, '%s', 1, '%s', %d)
                    """.formatted(workspaceId, projectId, skill, UUID.randomUUID(), analyzedAt, deleted)).get();
        }

        @Test
        @DisplayName("query: returns only the rows of the bound workspace and project")
        void query__boundToWorkspaceAndProject() {
            try (var response = query(client, projectA, FLAGS_QUERY, keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.readEntity(AnalyticsQueryResponse.class).results())
                        .extracting(node -> node.get("skill").asText())
                        .containsExactly("skill-a");
            }
        }

        @Test
        @DisplayName("query: another workspace's project, or another project in the workspace, returns no rows")
        void query__otherScopeReturnsNothing() {
            try (var response = query(client, projectB, FLAGS_QUERY, keyA, nameA)) {
                assertThat(response.readEntity(AnalyticsQueryResponse.class).results()).isEmpty();
            }
            try (var response = query(client, UUID.randomUUID(), FLAGS_QUERY, keyA, nameA)) {
                assertThat(response.readEntity(AnalyticsQueryResponse.class).results()).isEmpty();
            }
        }

        @Test
        @DisplayName("query: a table outside the account's list is rejected")
        void query__tableOutsideAccount() {
            try (var response = query(client, projectA,
                    "SELECT toJSONString(map('n', toString(count()))) AS result FROM authored_feedback_scores", keyA,
                    nameA)) {
                assertThat(response.getStatus()).isEqualTo(400);
            }
        }

        @Test
        @DisplayName("query and forwarding: a workspace not named __ai_spend_* is refused with 403")
        void notAiSpendWorkspace__forbidden() {
            String key = UUID.randomUUID().toString();
            String name = "plain-" + UUID.randomUUID();
            mockWorkspace(key, name, UUID.randomUUID().toString());

            try (var response = query(client, projectA, FLAGS_QUERY, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
            try (var response = skills(client, "/library", null, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
        }

        @Test
        @DisplayName("query and forwarding: a caller without project data view is refused with 403")
        void withoutPermission__forbidden() {
            String key = UUID.randomUUID().toString();
            String name = aiSpendName();
            mockWorkspace(key, name, UUID.randomUUID().toString());
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), key, name, "project_data_view");

            try (var response = query(client, projectA, FLAGS_QUERY, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
            try (var response = skills(client, "/reviews/state", null, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
        }

        @Test
        @DisplayName("forwarding: each route reaches its cost-api route with the caller's headers, status and body intact")
        void forwarding__fiveRoutes() {
            wireMock.server().stubFor(get(urlPathEqualTo(SKILLS + "/library")).willReturn(okJson("{\"skills\":[]}")));
            wireMock.server().stubFor(get(urlPathEqualTo(SKILLS + "/library/my-skill/versions"))
                    .willReturn(okJson("[]")));
            wireMock.server().stubFor(get(urlPathEqualTo(SKILLS + "/library/my-skill/versions/3"))
                    .willReturn(okJson("{\"version\":3}")));
            wireMock.server().stubFor(get(urlPathEqualTo(SKILLS + "/reviews/state"))
                    .willReturn(okJson("{\"skills\":[]}")));
            wireMock.server().stubFor(post(urlPathEqualTo(SKILLS + "/reviews"))
                    .willReturn(aResponse().withStatus(409).withHeader("Content-Type", "application/json")
                            .withBody("{\"detail\":\"already decided\"}")));

            for (var path : List.of("/library", "/library/my-skill/versions", "/library/my-skill/versions/3",
                    "/reviews/state")) {
                try (var response = skills(client, path, null, keyA, nameA)) {
                    assertThat(response.getStatus()).as(path + response.readEntity(String.class)).isEqualTo(200);
                }
                wireMock.server().verify(getRequestedFor(urlPathEqualTo(SKILLS + path))
                        .withHeader(HttpHeaders.AUTHORIZATION, equalTo(keyA))
                        .withHeader(RequestContext.WORKSPACE_HEADER, equalTo(nameA)));
            }
            try (var response = skills(client, "/library/my-skill/versions/3", null, keyA, nameA)) {
                assertThat(response.readEntity(String.class)).isEqualTo("{\"version\":3}");
            }
            try (var response = skills(client, "/reviews", "{\"skill_name\":\"my-skill\"}", keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(409);
                assertThat(response.readEntity(String.class)).isEqualTo("{\"detail\":\"already decided\"}");
            }
            wireMock.server().verify(postRequestedFor(urlPathEqualTo(SKILLS + "/reviews"))
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(keyA))
                    .withRequestBody(equalTo("{\"skill_name\":\"my-skill\"}")));
        }

        @ParameterizedTest
        @ValueSource(strings = {"/library/.bad/versions", "/library/bad!name/versions", "/library/my-skill/versions/0",
                "/library/my-skill/versions/abc"})
        @DisplayName("forwarding: an invalid skill name or version is rejected before cost-api is called")
        void forwarding__invalidPathParams(String path) {
            wireMock.server().resetRequests();

            try (var response = skills(client, path, null, keyA, nameA)) {
                assertThat(response.getStatus()).isBetween(400, 499);
            }
            assertThat(wireMock.server().getAllServeEvents()).noneMatch(
                    event -> event.getRequest().getUrl().startsWith(SKILLS));
        }

        @Test
        @DisplayName("sweep read: lists the (workspace, project) pairs with live flags in the window only")
        void flagsDao__listsPairsInWindow() {
            var pairs = new CipxSkillFlagsDAO(admin).findFlaggedWorkspaceProjects(
                    Instant.parse("2026-06-13T00:00:00Z"), Instant.parse("2026-06-14T00:00:00Z")).block();

            assertThat(pairs).containsExactlyInAnyOrder(
                    new CipxSkillFlagsDAO.WorkspaceProject(idA, projectA),
                    new CipxSkillFlagsDAO.WorkspaceProject(idB, projectB));
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class Disabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(false);

        @Test
        @DisplayName("both routes answer 501 when skill reviews are off")
        void off__notImplemented(ClientSupport client) {
            ClientSupportUtils.config(client);
            String key = UUID.randomUUID().toString();
            String name = aiSpendName();
            mockWorkspace(key, name, UUID.randomUUID().toString());

            try (var response = query(client, UUID.randomUUID(), "SELECT 1", key, name)) {
                assertThat(response.getStatus()).isEqualTo(501);
            }
            try (var response = skills(client, "/library", null, key, name)) {
                assertThat(response.getStatus()).isEqualTo(501);
            }
        }
    }
}
