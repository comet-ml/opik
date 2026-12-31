package com.comet.opik.api.resources.v1.priv;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.comet.opik.api.AuthDetailsHolder;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.WorkspaceNameHolder;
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
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.glassfish.jersey.client.ClientProperties;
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
import org.junit.jupiter.params.provider.MethodSource;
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

import static com.comet.opik.api.ReactServiceErrorResponse.MISSING_API_KEY;
import static com.comet.opik.api.ReactServiceErrorResponse.MISSING_WORKSPACE;
import static com.comet.opik.api.ReactServiceErrorResponse.NOT_ALLOWED_TO_ACCESS_WORKSPACE;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.domain.ProjectService.DEFAULT_WORKSPACE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.unauthorized;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.apache.commons.codec.digest.DigestUtils.sha256Hex;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("CheckAccess Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class AuthenticationResourceTest {

    public static final String URL_TEMPLATE = "%s/v1/private/auth";

    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String UNAUTHORISED_WORKSPACE_NAME = UUID.randomUUID().toString();
    // EM signals "not a member of organization" with 404, not 403 (OPIK-8554).
    private static final String NOT_A_MEMBER_WORKSPACE_NAME = UUID.randomUUID().toString();
    // A 404 that did not come from EM — an ingress or proxy answering, i.e. a misconfiguration.
    private static final String MISROUTED_WORKSPACE_NAME = UUID.randomUUID().toString();
    private static final String NOT_A_MEMBER_MESSAGE = "User is not a member of organization";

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

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(MYSQL.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .authCacheTtlInSeconds(60)
                .customConfigs(List.of(new CustomConfig("authentication.auditLogEnabled", "true")))
                .build());
    }

    private String baseURI;
    private ClientSupport client;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;

        ClientSupportUtils.config(client);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private final String fakeApikey = UUID.randomUUID().toString();
        private final String okApikey = UUID.randomUUID().toString();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(okApikey, 204, ""),
                    arguments(fakeApikey, 401, FAKE_API_KEY_MESSAGE),
                    arguments("", 401, MISSING_API_KEY));
        }

        @BeforeEach
        void setUp() {

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(fakeApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized().withHeader("Content-Type", "application/json")
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE, 401)))));

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(okApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(UNAUTHORISED_WORKSPACE_NAME)))
                            .willReturn(WireMock.forbidden()));

            // EM's actual answer for a non-member: 404 carrying its error envelope.
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(okApikey))
                            .withRequestBody(
                                    matchingJsonPath("$.workspaceName", matching(NOT_A_MEMBER_WORKSPACE_NAME)))
                            .willReturn(WireMock.notFound().withHeader("Content-Type", "application/json")
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(NOT_A_MEMBER_MESSAGE, 404)))));

            // A 404 from something that is not EM, i.e. the route is wrong rather than the user unentitled.
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(okApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(MISROUTED_WORKSPACE_NAME)))
                            .willReturn(WireMock.notFound().withHeader("Content-Type", "text/html")
                                    .withBody("<html><body>404 Not Found</body></html>")));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("check access: when api key is present, then return proper response")
        void checkAccess__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, int expectedStatus,
                String errorMessage) {

            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            checkProjectAccess(apiKey, workspaceName, expectedStatus, errorMessage);
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("check access for default workspace: when api key is present, then return proper response")
        void checkAccessForDefaultWorkspace__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey,
                int expectedStatus,
                String errorMessage) {

            mockTargetWorkspace(okApikey, DEFAULT_WORKSPACE_NAME, WORKSPACE_ID);

            checkProjectAccess(apiKey, DEFAULT_WORKSPACE_NAME, expectedStatus, errorMessage);
        }

        @ParameterizedTest
        @MethodSource
        void useInvalidWorkspace__thenReturnForbiddenResponse(String invalidWorkspaceName, String errorMessage) {

            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            checkProjectAccess(okApikey, invalidWorkspaceName, 403, errorMessage);
        }

        private Stream<Arguments> useInvalidWorkspace__thenReturnForbiddenResponse() {
            return Stream.of(
                    arguments("", MISSING_WORKSPACE),
                    arguments(UNAUTHORISED_WORKSPACE_NAME, NOT_ALLOWED_TO_ACCESS_WORKSPACE),
                    // The whole point of OPIK-8554, asserted at the HTTP boundary: EM's 404 has to reach the
                    // caller as 403 through AuthFilter and the exception mapper, not as the 500 it used to be.
                    arguments(NOT_A_MEMBER_WORKSPACE_NAME, NOT_ALLOWED_TO_ACCESS_WORKSPACE));
        }

        @DisplayName("check access: when a 404 did not come from EM, then it stays a server error")
        @Test
        void useMisroutedReactService__thenReturnServerError() {
            // The 404 -> 403 mapping is narrowed to EM's error envelope on purpose. A misconfigured
            // reactService URL must not be reported as an entitlement decision. The message is Dropwizard's generated one and carries an incident id, so only the status is
            // asserted here.
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var request = AuthDetailsHolder.builder().build();
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, MISROUTED_WORKSPACE_NAME)
                    .post(Entity.entity(request, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(500);
            }
        }

        @ParameterizedTest
        @MethodSource
        void getWorkspaceName(String apiKey, int expectedStatus,
                String errorMessage) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            getAndAsserWorkspaceName(apiKey, workspaceName, expectedStatus, errorMessage);
        }

        private Stream<Arguments> getWorkspaceName() {
            return Stream.of(
                    arguments(okApikey, 200, ""),
                    arguments(fakeApikey, 401, FAKE_API_KEY_MESSAGE),
                    arguments("", 401, MISSING_API_KEY));
        }

        private void checkProjectAccess(String apiKey,
                String workspaceName,
                int expectedStatus,
                String expectedErrorMessage) {
            var request = AuthDetailsHolder.builder().build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.entity(request, MediaType.APPLICATION_JSON_TYPE))) {

                if (expectedStatus == 204) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
                    var actualError = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                    assertThat(actualError.getMessage()).isEqualTo(expectedErrorMessage);
                }
            }
        }

        private void getAndAsserWorkspaceName(String apiKey,
                String workspaceName,
                int expectedStatus,
                String expectedErrorMessage) {

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("workspace")
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
                if (expectedStatus == 200) {
                    assertThat(actualResponse.readEntity(WorkspaceNameHolder.class).workspaceName())
                            .isEqualTo(workspaceName);
                } else {
                    var actualError = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                    assertThat(actualError.getMessage()).isEqualTo(expectedErrorMessage);
                }
            }
        }
    }

    @Nested
    @DisplayName("Audit log:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AuditLog {

        private static final String CLIENT_IP = "203.0.113.7";
        private static final String SPOOFED_IP = "198.51.100.1";

        /** What the audit logger writes. Lines are written after the response is sent, so they are awaited. */
        private final AuditLines auditLines = new AuditLines();

        private final String user = random();
        private final String workspaceName = random();
        private final String workspaceId = UUID.randomUUID().toString();
        private final String apiKeyId = UUID.randomUUID().toString();

        private ProjectResourceClient projectResourceClient;

        private static class AuditLines extends AppenderBase<ILoggingEvent> {

            private final List<String> lines = new CopyOnWriteArrayList<>();

            @Override
            protected void append(ILoggingEvent event) {
                lines.add(event.getFormattedMessage());
            }
        }

        @BeforeAll
        void setUpAuditLog() {
            this.projectResourceClient = new ProjectResourceClient(client, baseURI,
                    PodamFactoryUtils.newPodamFactory());
            auditLines.start();
            auditLogger().addAppender(auditLines);
        }

        @AfterAll
        void tearDownAuditLog() {
            auditLogger().detachAppender(auditLines);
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
                    """.formatted(user, workspaceName, workspaceId, apiKeyId, CLIENT_IP, method, route, status,
                    userAgent);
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
            assertThat(auditLine(userAgent))
                    .isEqualTo(apiKeyLine("POST", "/v1/private/otel/v1/traces", 200, userAgent));
        }

        @Test
        @DisplayName("a session request logs a hash of the session and no key id")
        void session() {
            var session = random();
            var userAgent = random();
            AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), session, workspaceName, workspaceId,
                    user);

            var status = call("/v1/private/projects", userAgent, builder -> builder
                    .cookie(SESSION_COOKIE, session)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .buildGet());

            assertThat(status).isEqualTo(200);
            // The session stub answers with an empty workspace name
            assertThat(auditLine(userAgent)).isEqualTo(
                    """
                            Auth audit result="authenticated" authType="session" user="%s" workspace="" workspaceId="%s" \
                            sessionHash="%s" clientIp="%s" method="GET" route="/v1/private/projects" status="200" userAgent="%s"\
                            """
                            .formatted(user, workspaceId, sha256Hex(session), CLIENT_IP, userAgent));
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
            AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), session, workspaceName, workspaceId,
                    user);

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
}
