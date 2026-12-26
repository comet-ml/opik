package com.comet.opik.api.resources.v1.internal;

import com.clickhouse.client.api.Client;
import com.comet.opik.api.AnalyticsQueryRequest;
import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.LogCaptureUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.v1.jobs.AgentInsightsReportJob;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.http.Fault;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.requestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** Skill reviews' two internal routes: the Cost Intelligence query route and the cost-api forwarding routes. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Skill reviews internal resources")
class SkillReviewsResourcesTest {

    private static final String USER = UUID.randomUUID().toString();
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final String SKILLS = "/v1/private/ai-spend/skills";
    private static final String TRIGGER_PATH = "/opik/ollie/generate-agent-insights";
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
                        new CustomConfig("cipxTokenValidation.url", wireMock.runtimeInfo().getHttpBaseUrl()),
                        new CustomConfig("agentInsightsReport.triggerUrl",
                                wireMock.runtimeInfo().getHttpBaseUrl() + TRIGGER_PATH),
                        new CustomConfig("agentInsightsReport.streamName", "skill-reviews-" + UUID.randomUUID()),
                        new CustomConfig("agentInsightsReport.skillReviewsMaxProjectsPerWorkspace", "2")))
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
                : request.post(Entity.json(JsonUtils.getJsonNodeFromString(body)));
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
        private final UUID projectA = ID_GENERATOR.generateId();
        private final UUID projectB = ID_GENERATOR.generateId();
        private Client admin;
        private ClientSupport client;

        @BeforeAll
        void setUp(ClientSupport client) throws Exception {
            wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH)).willReturn(aResponse().withStatus(202)));
            this.client = client;
            ClientSupportUtils.config(client);
            mockWorkspace(keyA, nameA, idA);
            mockWorkspace(keyB, nameB, idB);
            admin = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME).buildClient();
            insertFlag(idA, projectA, "skill-a", Instant.parse("2026-06-13T10:00:00Z"), 0);
            insertFlag(idB, projectB, "skill-b", Instant.parse("2026-06-13T11:00:00Z"), 0);
        }

        /** Written as SQL because only cost-api writes this table. */
        private void insertFlag(String workspaceId, UUID projectId, String skill, Instant analyzedAt, int deleted)
                throws Exception {
            admin.execute(
                    """
                            INSERT INTO %s.cipx_session_skill_flags (workspace_id, project_id, skill, flag, session_id, turn,
                                trace_id, pass_version, analyzed_at, is_deleted)
                            VALUES ('%s', '%s', '%s', 'workaround', 's1', 1, '%s', 1, parseDateTime64BestEffort('%s', 6, 'UTC'), %d)
                            """
                            .formatted(DATABASE_NAME, workspaceId, projectId, skill, ID_GENERATOR.generateId(),
                                    analyzedAt, deleted))
                    .get();
        }

        @Test
        @DisplayName("query: returns only the rows of the bound workspace and project")
        void query__boundToWorkspaceAndProject() {
            try (var response = query(client, projectA, FLAGS_QUERY, keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.readEntity(AnalyticsQueryResponse.class).results())
                        .containsExactly(JsonUtils.getMapper().createObjectNode()
                                .put("skill", "skill-a").put("workspace_id", idA)
                                .put("project_id", projectA.toString()));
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
        @DisplayName("query: ClickHouse's error quotes the data it read, which reaches neither the caller nor the logs")
        void query__failureKeepsDataOutOfLogs() throws Exception {
            var project = ID_GENERATOR.generateId();
            var marker = RandomStringUtils.secure().nextAlphanumeric(32);
            insertFlag(idA, project, marker, Instant.parse("2026-06-01T10:00:00Z"), 0);
            var status = new AtomicInteger();
            var body = new AtomicReference<String>();

            var events = LogCaptureUtils.logEventsOf(() -> {
                try (var response = query(client, project,
                        "SELECT toJSONString(toInt64(skill)) AS result FROM cipx_session_skill_flags", keyA, nameA)) {
                    status.set(response.getStatus());
                    body.set(response.readEntity(String.class));
                }
            });

            assertThat(status).hasValue(400);
            assertThat(body.get()).doesNotContain(marker);
            assertThat(events).noneMatch(event -> event.contains(marker));
            assertThat(events).anyMatch(event -> event.contains("ClickHouse error code '6'"));
        }

        @Test
        @DisplayName("query: a table outside the account's list is rejected")
        void query__tableOutsideAccount() {
            try (var response = query(client, projectA,
                    "SELECT toJSONString(map('n', toString(count()))) AS result FROM authored_feedback_scores", keyA,
                    nameA)) {
                assertThat(response.getStatus()).isEqualTo(400);
                assertThat(response.readEntity(String.class)).contains("Query rejected: access denied");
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

        static Stream<Arguments> routes() {
            return Stream.of(
                    arguments("GET", "/skills/library"),
                    arguments("GET", "/skills/library/my-skill/versions"),
                    arguments("GET", "/skills/library/my-skill/versions/3"),
                    arguments("GET", "/skills/reviews/state"),
                    arguments("POST", "/skills/reviews"));
        }

        @ParameterizedTest(name = "{0} {1}")
        @MethodSource("routes")
        @DisplayName("forwarding: a caller without project data view, or without a credential, is refused")
        void withoutPermission__refused(String method, String path) {
            String key = UUID.randomUUID().toString();
            String name = aiSpendName();
            mockWorkspace(key, name, UUID.randomUUID().toString());
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), key, name, "project_data_view");
            wireMock.server().resetRequests();

            try (var response = call(method, path, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
            try (var response = call(method, path, null, name)) {
                assertThat(response.getStatus()).isEqualTo(401);
            }
            assertThat(wireMock.server().getAllServeEvents()).noneMatch(
                    event -> event.getRequest().getUrl().startsWith(SKILLS));
        }

        private Response call(String method, String path, String apiKey, String workspaceName) {
            var request = client.target(TestUtils.getBaseUrl(client) + "/v1/internal/cost-intelligence" + path)
                    .request()
                    .header(RequestContext.WORKSPACE_HEADER, workspaceName);
            if (apiKey != null) {
                request.header(HttpHeaders.AUTHORIZATION, apiKey);
            }
            return "POST".equals(method) ? request.post(Entity.json("{}")) : request.get();
        }

        @Test
        @DisplayName("query: a caller without project data view, or without a credential, is refused")
        void query__withoutPermission__refused() {
            String key = UUID.randomUUID().toString();
            String name = aiSpendName();
            mockWorkspace(key, name, UUID.randomUUID().toString());
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), key, name, "project_data_view");

            try (var response = query(client, projectA, FLAGS_QUERY, key, name)) {
                assertThat(response.getStatus()).isEqualTo(403);
            }
            try (var response = query(client, projectA, FLAGS_QUERY, null, name)) {
                assertThat(response.getStatus()).isEqualTo(401);
            }
        }

        @ParameterizedTest(name = "chunked={0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("forwarding: a review over 2 MiB is refused with 413 before cost-api is called")
        void forwarding__oversizedReview(boolean chunked) throws Exception {
            wireMock.server().resetRequests();

            assertThat(postReview(client, 2 * 1024 * 1024 + 1, chunked, keyA, nameA)).isEqualTo(413);

            assertThat(wireMock.server().getAllServeEvents()).noneMatch(
                    event -> event.getRequest().getUrl().startsWith(SKILLS));
        }

        @Test
        @DisplayName("forwarding: 502 when cost-api breaks the connection")
        void forwarding__costApiUnreachable() {
            var broken = "/library/broken-%s/versions".formatted(RandomStringUtils.secure().nextAlphanumeric(8));
            wireMock.server().stubFor(get(urlPathEqualTo(SKILLS + broken))
                    .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

            try (var response = skills(client, broken, null, keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(502);
            }
        }

        static Stream<Arguments> forwarding__passesTheCallThrough() {
            return Stream.of(
                    arguments("GET", "/library", 200),
                    arguments("GET", "/library/my-skill/versions", 200),
                    arguments("GET", "/library/my-skill/versions/3", 404),
                    arguments("GET", "/reviews/state", 200),
                    arguments("POST", "/reviews", 409));
        }

        @ParameterizedTest(name = "{0} {1}")
        @MethodSource
        @DisplayName("forwarding: cost-api gets the caller's key, workspace and body, the caller its status and body")
        void forwarding__passesTheCallThrough(String method, String path, int status) {
            var sent = "{\"sent\":\"%s\"}".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            var answered = "{\"answered\":\"%s\"}".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
            wireMock.server().stubFor(request(method, urlPathEqualTo(SKILLS + path))
                    .willReturn(okJson(answered).withStatus(status)));

            try (var response = skills(client, path, "POST".equals(method) ? sent : null, keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(status);
                assertThat(response.readEntity(String.class)).isEqualTo(answered);
            }

            var forwarded = requestedFor(method, urlPathEqualTo(SKILLS + path))
                    .withHeader(HttpHeaders.AUTHORIZATION, equalTo(keyA))
                    .withHeader(RequestContext.WORKSPACE_HEADER, equalTo(nameA));
            wireMock.server().verify("POST".equals(method)
                    ? forwarded.withRequestBody(equalTo(sent))
                    : forwarded);
        }

        static Stream<Arguments> forwarding__invalidPathParams() {
            return Stream.of(
                    arguments("/library/.bad/versions", 400),
                    arguments("/library/bad!name/versions", 400),
                    arguments("/library/my-skill/versions/0", 400),
                    arguments("/library/my-skill/versions/abc", 404));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("forwarding: an invalid skill name or version is rejected before cost-api is called")
        void forwarding__invalidPathParams(String path, int status) {
            wireMock.server().resetRequests();

            try (var response = skills(client, path, null, keyA, nameA)) {
                assertThat(response.getStatus()).isEqualTo(status);
            }
            assertThat(wireMock.server().getAllServeEvents()).noneMatch(
                    event -> event.getRequest().getUrl().startsWith(SKILLS));
        }

        @Test
        @DisplayName("sweep: the most flagged projects of a workspace reach the platform as skill reviews runs")
        void sweep__triggersARunPerFlaggedProject(@Jit AgentInsightsReportJob job) throws Exception {
            // A random past day, so that no other run's flags are in it.
            var start = LocalDate.of(2020, 1, 1).plusDays(RandomUtils.secure().randomInt(0, 1_800))
                    .atStartOfDay(ZoneOffset.UTC).toInstant();
            var end = start.plus(1, ChronoUnit.DAYS);
            String workspace = UUID.randomUUID().toString();
            // The configured cap is 2: the third project is left out.
            var busiest = flagged(workspace, start, 3);
            var second = flagged(workspace, start, 2);
            flagged(workspace, start, 1);
            // Its flags are outside the window: the last instant before it, and the first after it.
            flagged(UUID.randomUUID().toString(), start.minus(1, ChronoUnit.MICROS), 1);
            flagged(UUID.randomUUID().toString(), end, 1);
            // A live flag and its later deletion.
            var deleted = ID_GENERATOR.generateId();
            String deletedWorkspace = UUID.randomUUID().toString();
            insertFlag(deletedWorkspace, deleted, "gone", start.plus(1, ChronoUnit.HOURS), 0);
            insertFlag(deletedWorkspace, deleted, "gone", start.plus(2, ChronoUnit.HOURS), 1);

            job.runSkillReviewsSweep(start, end).block();

            var runs = Awaitility.await().atMost(20, TimeUnit.SECONDS).until(() -> triggeredRuns(start),
                    triggered -> triggered.size() >= 2);
            assertThat(runs).containsExactlyInAnyOrder(run(workspace, busiest, start, end),
                    run(workspace, second, start, end));
        }

        private UUID flagged(String workspaceId, Instant at, int flags) throws Exception {
            var project = ID_GENERATOR.generateId();
            for (int i = 0; i < flags; i++) {
                insertFlag(workspaceId, project, "skill-%d".formatted(i), at, 0);
            }
            return project;
        }

        private List<JsonNode> triggeredRuns(Instant periodStart) {
            return wireMock.server().findAll(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))).stream()
                    .map(trigger -> JsonUtils.getJsonNodeFromString(trigger.getBodyAsString()))
                    .filter(body -> body.get("period_start").asLong() == periodStart.getEpochSecond())
                    .<JsonNode>map(body -> ((ObjectNode) body)
                            .put("period_start", body.get("period_start").asLong())
                            .put("period_end", body.get("period_end").asLong())
                            .without("report_id"))
                    .toList();
        }

        private static JsonNode run(String workspaceId, UUID projectId, Instant start, Instant end) {
            return JsonUtils.getMapper().createObjectNode()
                    .put("report_type", "skill_reviews")
                    .put("project_id", projectId.toString())
                    .put("workspace_id", workspaceId)
                    .put("period_start", start.getEpochSecond())
                    .put("period_end", end.getEpochSecond())
                    .put("trigger_source", "scheduled")
                    .putNull("custom_prompt");
        }
    }

    /** Posts a review of {@code size} bytes; a chunked one carries no Content-Length. */
    private int postReview(ClientSupport client, int size, boolean chunked, String apiKey, String workspaceName)
            throws Exception {
        byte[] body = "{\"pad\":\"%s\"}".formatted("a".repeat(size - 10)).getBytes(StandardCharsets.UTF_8);
        assertThat(body).hasSize(size);
        var publisher = chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
                : HttpRequest.BodyPublishers.ofByteArray(body);
        try (var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            return http.send(HttpRequest
                    .newBuilder(URI.create(
                            TestUtils.getBaseUrl(client) + "/v1/internal/cost-intelligence/skills/reviews"))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                    .POST(publisher).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class Disabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(false);

        @Test
        @DisplayName("both routes answer 501 when skill reviews are off, before reading an oversized body")
        void off__notImplemented(ClientSupport client) throws Exception {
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
            assertThat(postReview(client, 2 * 1024 * 1024 + 1, true, key, name)).isEqualTo(501);
        }
    }
}
