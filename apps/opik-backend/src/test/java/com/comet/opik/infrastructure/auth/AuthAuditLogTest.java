package com.comet.opik.infrastructure.auth;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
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
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.glassfish.jersey.client.ClientProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.unauthorized;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.apache.commons.codec.digest.DigestUtils.sha256Hex;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Auth Audit Log Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class AuthAuditLogTest {

    private static final String CLIENT_IP = "203.0.113.7";
    private static final String SPOOFED_IP = "198.51.100.1";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE_CONTAINER, ZOOKEEPER_CONTAINER).join();
        wireMock = WireMockUtils.startWireMock();
        var databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);
        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);
        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(MYSQL.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .authCacheTtlInSeconds(60)
                .customConfigs(List.of(new CustomConfig("authentication.auditLogEnabled", "true")))
                .build());
    }

    /** What the audit logger writes. Lines are written after the response is sent, so they are awaited. */
    private final AuditLines auditLines = new AuditLines();

    private final String user = random();
    private final String workspaceName = random();
    private final String workspaceId = UUID.randomUUID().toString();
    private final String apiKeyId = UUID.randomUUID().toString();

    private ClientSupport client;
    private String baseURI;
    private ProjectResourceClient projectResourceClient;

    private static class AuditLines extends AppenderBase<ILoggingEvent> {

        private final List<String> lines = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            lines.add(event.getFormattedMessage());
        }
    }

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.client = client;
        this.baseURI = TestUtils.getBaseUrl(client);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, PodamFactoryUtils.newPodamFactory());
        ClientSupportUtils.config(client);
        auditLines.start();
        auditLogger().addAppender(auditLines);
    }

    @AfterAll
    void tearDownAll() {
        auditLogger().detachAppender(auditLines);
        wireMock.server().stop();
    }

    /** Named as a deployment's logging configuration names it. */
    private static Logger auditLogger() {
        return (Logger) LoggerFactory.getLogger("opik.audit.auth");
    }

    private static String random() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }

    private String mockApiKey() {
        var apiKey = random();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .willReturn(okJson(JsonUtils.writeValueAsString(Map.of(
                        "user", user,
                        "workspaceId", workspaceId,
                        "workspaceName", workspaceName,
                        "apiKeyId", apiKeyId)))));
        return apiKey;
    }

    /** Calls the path with a user agent of its own, by which {@link #auditLine} finds the request's line. */
    private int call(String path, String userAgent, Function<Invocation.Builder, Invocation> request) {
        var builder = client.target(baseURI + path)
                .property(ClientProperties.FOLLOW_REDIRECTS, false)
                .request()
                .header(HttpHeaders.USER_AGENT, userAgent)
                .header("X-Forwarded-For", "%s, %s".formatted(SPOOFED_IP, CLIENT_IP));
        try (var response = request.apply(builder).invoke()) {
            response.readEntity(String.class);
            return response.getStatus();
        }
    }

    private int getProjects(String apiKey, String userAgent) {
        return call("/v1/private/projects", userAgent, builder -> builder
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .buildGet());
    }

    private List<String> linesOf(String userAgent) {
        return auditLines.lines.stream().filter(line -> line.contains(userAgent)).toList();
    }

    /** The only line of the request: still the only one a moment after it was written. */
    private String auditLine(String userAgent) {
        Awaitility.await()
                .during(Duration.ofMillis(300))
                .atMost(Duration.ofSeconds(10))
                .until(() -> linesOf(userAgent).size() == 1);
        return linesOf(userAgent).getFirst();
    }

    private String apiKeyLine(String method, String route, int status, String userAgent) {
        return """
                Auth audit result="authenticated" authType="api_key" user="%s" workspace="%s" workspaceId="%s" \
                apiKeyId="%s" clientIp="%s" method="%s" route="%s" status="%s" userAgent="%s"\
                """.formatted(user, workspaceName, workspaceId, apiKeyId, CLIENT_IP, method, route, status, userAgent);
    }

    private static String failedLine(int status, String userAgent) {
        return """
                Auth audit result="failed" clientIp="%s" method="GET" route="/v1/private/projects" status="%s" \
                userAgent="%s"\
                """.formatted(CLIENT_IP, status, userAgent);
    }

    @Test
    @DisplayName("an API key request logs its user, workspace and key id, also when served from the auth cache")
    void apiKey() {
        var apiKey = mockApiKey();
        var uncached = random();
        var cached = random();

        assertThat(getProjects(apiKey, uncached)).isEqualTo(200);
        assertThat(getProjects(apiKey, cached)).isEqualTo(200);

        wireMock.server().verify(1, postRequestedFor(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey)));
        assertThat(auditLine(uncached)).isEqualTo(apiKeyLine("GET", "/v1/private/projects", 200, uncached));
        assertThat(auditLine(cached)).isEqualTo(apiKeyLine("GET", "/v1/private/projects", 200, cached));
    }

    @Test
    @DisplayName("the route is the endpoint's template and the status is the response's, not the authentication's")
    void routeAndStatus() {
        var apiKey = mockApiKey();
        var userAgent = random();

        var status = call("/v1/private/projects/" + UUID.randomUUID(), userAgent, builder -> builder
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .buildGet());

        assertThat(status).isEqualTo(404);
        assertThat(auditLine(userAgent)).isEqualTo(apiKeyLine("GET", "/v1/private/projects/{id}", 404, userAgent));
    }

    @Test
    @DisplayName("a streaming endpoint logs one line")
    void streaming() {
        var apiKey = mockApiKey();
        var userAgent = random();
        var projectName = random();
        projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var status = call("/v1/private/traces/search", userAgent, builder -> builder
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .buildPost(Entity.json(Map.of("project_name", projectName))));

        assertThat(status).isEqualTo(200);
        assertThat(auditLine(userAgent)).isEqualTo(apiKeyLine("POST", "/v1/private/traces/search", 200, userAgent));
    }

    @Test
    @DisplayName("a request whose endpoint checks a second permission still logs one line")
    void secondPermissionCheck() {
        var apiKey = mockApiKey();
        var userAgent = random();
        var export = """
                {"resourceSpans":[{"scopeSpans":[{"spans":[{
                  "traceId":"%s","spanId":"%s","name":"span",
                  "startTimeUnixNano":"%s000000","endTimeUnixNano":"%s000000",
                  "attributes":[
                    {"key":"gen_ai.evaluation.name","value":{"stringValue":"accuracy"}},
                    {"key":"gen_ai.evaluation.score.value","value":{"doubleValue":0.5}}]}]}]}]}
                """.formatted(RandomStringUtils.secure().next(32, "123456789abcdef"),
                RandomStringUtils.secure().next(16, "123456789abcdef"),
                System.currentTimeMillis() - 1_000, System.currentTimeMillis());

        var status = call("/v1/private/otel/v1/traces", userAgent, builder -> builder
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .buildPost(Entity.json(export)));

        assertThat(status).isEqualTo(200);
        wireMock.server().verify(2, postRequestedFor(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey)));
        assertThat(auditLine(userAgent)).isEqualTo(apiKeyLine("POST", "/v1/private/otel/v1/traces", 200, userAgent));
    }

    @Test
    @DisplayName("a session request logs a hash of the session and no key id")
    void session() {
        var session = random();
        var userAgent = random();
        AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), session, workspaceName, workspaceId, user);

        var status = call("/v1/private/projects", userAgent, builder -> builder
                .cookie(SESSION_COOKIE, session)
                .header(WORKSPACE_HEADER, workspaceName)
                .buildGet());

        assertThat(status).isEqualTo(200);
        // The session stub answers with an empty workspace name
        assertThat(auditLine(userAgent)).isEqualTo("""
                Auth audit result="authenticated" authType="session" user="%s" workspace="" workspaceId="%s" \
                sessionHash="%s" clientIp="%s" method="GET" route="/v1/private/projects" status="200" userAgent="%s"\
                """.formatted(user, workspaceId, sha256Hex(session), CLIENT_IP, userAgent));
    }

    @Test
    @DisplayName("a session redirect, whose cookie only the endpoint verifies, is logged as unverified")
    void sessionRedirect() {
        var session = random();
        var userAgent = random();
        AuthTestUtils.mockSessionWorkspaces(wireMock.server(), session, Map.of(workspaceId, workspaceName));

        var status = call("/v1/session/redirect/projects?trace_id=%s&path=aHR0cDovL2xvY2FsaG9zdA=="
                .formatted(UUID.randomUUID()), userAgent,
                builder -> builder
                        .cookie(SESSION_COOKIE, session)
                        .buildGet());

        assertThat(status).isEqualTo(404);
        assertThat(auditLine(userAgent)).isEqualTo("""
                Auth audit result="unverified" authType="session" sessionHash="%s" clientIp="%s" method="GET" \
                route="/v1/session/redirect/projects" status="404" userAgent="%s"\
                """.formatted(sha256Hex(session), CLIENT_IP, userAgent));
    }

    @Test
    @DisplayName("a rejected key, a missing key and a failing auth service log no identity")
    void failed() {
        var rejectedKey = random();
        var brokenKey = random();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(rejectedKey)).willReturn(unauthorized()));
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(brokenKey)).willReturn(serverError()));
        var rejected = random();
        var missing = random();
        var broken = random();

        assertThat(getProjects(rejectedKey, rejected)).isEqualTo(401);
        assertThat(getProjects("", missing)).isEqualTo(401);
        assertThat(getProjects(brokenKey, broken)).isEqualTo(500);

        assertThat(auditLine(rejected)).isEqualTo(failedLine(401, rejected));
        assertThat(auditLine(missing)).isEqualTo(failedLine(401, missing));
        assertThat(auditLine(broken)).isEqualTo(failedLine(500, broken));
    }

    @Test
    @DisplayName("the user agent is capped and can't forge a field")
    void userAgent() {
        var apiKey = mockApiKey();
        var id = random();

        assertThat(getProjects(apiKey, "%s\" user=\"admin%s".formatted(id, "x".repeat(300)))).isEqualTo(200);

        // 256 characters: the id's 32, the 13 of the forged field and 211 of the padding
        assertThat(auditLine(id)).isEqualTo(apiKeyLine("GET", "/v1/private/projects", 200,
                "%s\\\" user=\\\"admin%s".formatted(id, "x".repeat(211))));
    }

    @Test
    @DisplayName("raising the general and Opik log levels doesn't silence the audit line")
    void logLevels() {
        var apiKey = mockApiKey();
        var userAgent = random();
        var loggers = Stream.of(org.slf4j.Logger.ROOT_LOGGER_NAME, "com.comet")
                .map(name -> (Logger) LoggerFactory.getLogger(name))
                .toList();
        var previousLevels = loggers.stream().map(Logger::getLevel).toList();
        loggers.forEach(logger -> logger.setLevel(Level.ERROR));
        try {
            assertThat(getProjects(apiKey, userAgent)).isEqualTo(200);

            assertThat(auditLine(userAgent)).isEqualTo(apiKeyLine("GET", "/v1/private/projects", 200, userAgent));
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).setLevel(previousLevels.get(i));
            }
        }
    }

    @Test
    @DisplayName("the API key and the session never reach the logs")
    void credentialsAreNotLogged() {
        var apiKey = mockApiKey();
        var rejectedKey = random();
        var session = random();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(rejectedKey)).willReturn(unauthorized()));
        AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), session, workspaceName, workspaceId, user);

        var logs = LogCaptureUtils.logEventsOf(() -> {
            var withKey = random();
            var withRejectedKey = random();
            var withSession = random();
            getProjects(apiKey, withKey);
            getProjects(rejectedKey, withRejectedKey);
            call("/v1/private/projects", withSession, builder -> builder
                    .cookie(SESSION_COOKIE, session)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .buildGet());
            List.of(withKey, withRejectedKey, withSession).forEach(this::auditLine);
        });

        assertThat(logs).filteredOn(line -> line.startsWith("Auth audit ")).hasSizeGreaterThanOrEqualTo(3);
        assertThat(logs).noneMatch(line -> line.contains(apiKey) || line.contains(rejectedKey)
                || line.contains(session));
    }
}
