package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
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

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.ProtectedEndpoint.delete;
import static com.comet.opik.api.resources.utils.ProtectedEndpoint.patch;
import static com.comet.opik.api.resources.utils.ProtectedEndpoint.post;
import static com.comet.opik.api.resources.utils.ProtectedEndpoint.put;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.AGENT_CONFIG_UPDATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.AGENT_PLAYGROUND_USE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.AI_PROVIDER_UPDATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DAILY_BRIEFING_CONFIGURE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DAILY_BRIEFING_USE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DIAGNOSTICS_CONFIGURE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DIAGNOSTICS_USE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.ENVIRONMENT_UPDATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.FEEDBACK_DEFINITION_UPDATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.GENERATIVE_UI_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PLAYGROUND_USE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_DATA_VIEW;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_EDIT;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_DELETE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE;

/**
 * Checks the permission each endpoint asks Comet for. {@link RequiredPermissionsCoverageArchTest} only proves that
 * a write declares some permission read-only roles don't hold; this table pins which one, so a wrong mapping fails.
 * Endpoints gated before this table existed may still be tested in their resource's test class instead.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class RequiredPermissionsEndpointsTest {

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

        APP = newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .authCacheTtlInSeconds(null)
                // Feature-toggled resources answer 404 before the auth filter runs while their toggle is off.
                .customConfigs(List.of(
                        new CustomConfig("serviceToggles.ollieEnabled", "true"),
                        new CustomConfig("serviceToggles.agentInsightsGuidanceEnabled", "true"),
                        new CustomConfig("serviceToggles.evaluationStartersEnabled", "true"),
                        new CustomConfig("customCharts.enabled", "true")))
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

    static Stream<ProtectedEndpoint> protectedEndpoints() {
        var id = UUID.randomUUID();
        var priv = "/v1/private";
        var internal = "/v1/internal";
        var runner = priv + "/local-runners/" + id;
        return Stream.of(
                // Projects
                patch(priv + "/projects/" + id, PROJECT_EDIT),
                post(priv + "/welcome-wizard", PROJECT_CREATE),

                // Feedback definitions
                post(priv + "/feedback-definitions", FEEDBACK_DEFINITION_UPDATE),
                put(priv + "/feedback-definitions/" + id, FEEDBACK_DEFINITION_UPDATE),
                delete(priv + "/feedback-definitions/" + id, FEEDBACK_DEFINITION_UPDATE),
                post(priv + "/feedback-definitions/delete", FEEDBACK_DEFINITION_UPDATE),

                // Environments
                post(priv + "/environments", ENVIRONMENT_UPDATE),
                patch(priv + "/environments/" + id, ENVIRONMENT_UPDATE),
                post(priv + "/environments/delete", ENVIRONMENT_UPDATE),

                // Agent configurations
                post(priv + "/agent-configs/blueprints", AGENT_CONFIG_UPDATE),
                patch(priv + "/agent-configs/blueprints", AGENT_CONFIG_UPDATE),
                post(priv + "/agent-configs/blueprints/remove-keys", AGENT_CONFIG_UPDATE),
                post(priv + "/agent-configs/blueprints/projects/" + id + "/masks/" + id, AGENT_CONFIG_UPDATE),
                post(priv + "/agent-configs/blueprints/environments", AGENT_CONFIG_UPDATE),
                put(priv + "/agent-configs/blueprints/environments/prod/projects/" + id, AGENT_CONFIG_UPDATE),
                delete(priv + "/agent-configs/blueprints/environments/prod/projects/" + id, AGENT_CONFIG_UPDATE),

                // Diagnostics
                post(priv + "/agent-insights/jobs/" + id, DIAGNOSTICS_USE),
                post(priv + "/agent-insights/jobs/" + id + "/trigger", DIAGNOSTICS_USE),
                put(priv + "/agent-insights/jobs/" + id + "/guidance", DIAGNOSTICS_USE),
                patch(priv + "/agent-insights/jobs/" + id, DIAGNOSTICS_CONFIGURE),
                post(priv + "/agent-insights/issues", DIAGNOSTICS_USE),
                patch(priv + "/agent-insights/issues/" + id, DIAGNOSTICS_USE),
                post(priv + "/report-failures", DIAGNOSTICS_USE),

                // Daily briefing
                post(priv + "/projects/" + id + "/reports/generate", DAILY_BRIEFING_USE),
                post(priv + "/projects/" + id + "/reports/" + id + "/complete", DAILY_BRIEFING_USE),
                put(priv + "/projects/" + id + "/reports/preferences", DAILY_BRIEFING_CONFIGURE),

                // Workspace settings and AI providers
                post(priv + "/retention/rules", WORKSPACE_SETTINGS_CONFIGURE),
                delete(priv + "/retention/rules/" + id, WORKSPACE_SETTINGS_CONFIGURE),
                post(priv + "/ollama/test-connection", AI_PROVIDER_UPDATE),
                post(priv + "/ollama/models", AI_PROVIDER_UPDATE),

                // Playgrounds, local runners and pairing
                post(priv + "/chat/completions", PLAYGROUND_USE),
                delete(runner, AGENT_PLAYGROUND_USE),
                put(runner + "/agents", AGENT_PLAYGROUND_USE),
                patch(runner + "/checklist", AGENT_PLAYGROUND_USE),
                post(runner + "/heartbeats", AGENT_PLAYGROUND_USE),
                post(priv + "/local-runners/jobs", AGENT_PLAYGROUND_USE),
                post(runner + "/jobs/next", AGENT_PLAYGROUND_USE),
                post(priv + "/local-runners/jobs/" + id + "/logs", AGENT_PLAYGROUND_USE),
                post(priv + "/local-runners/jobs/" + id + "/results", AGENT_PLAYGROUND_USE),
                post(priv + "/local-runners/jobs/" + id + "/cancel", AGENT_PLAYGROUND_USE),
                post(runner + "/bridge/commands", AGENT_PLAYGROUND_USE),
                post(runner + "/bridge/commands/next", AGENT_PLAYGROUND_USE),
                post(runner + "/bridge/commands/" + id + "/results", AGENT_PLAYGROUND_USE),
                post(priv + "/pairing/sessions", AGENT_PLAYGROUND_USE),
                post(priv + "/pairing/sessions/" + id + "/activate", AGENT_PLAYGROUND_USE),

                // Logging and deleting traces and spans
                post(priv + "/guardrails", TRACE_SPAN_THREAD_LOG),
                post(priv + "/guardrails/validations", TRACE_SPAN_THREAD_LOG),
                put(priv + "/assertion-results", TRACE_SPAN_THREAD_LOG),
                post(priv + "/attachment/upload-start", TRACE_SPAN_THREAD_LOG),
                post(priv + "/attachment/upload-complete", TRACE_SPAN_THREAD_LOG),
                put(priv + "/attachment/upload?file_name=a.txt&entity_type=trace&entity_id=" + id,
                        TRACE_SPAN_THREAD_LOG),
                post(priv + "/attachment/delete", TRACE_DELETE),
                delete(priv + "/spans/" + id, TRACE_DELETE),

                // Generative UI
                post(internal + "/dashboard-saved-queries", GENERATIVE_UI_CREATE),

                // Evaluation starters
                post(internal + "/evaluation-starters/builds/" + id + "/report", DATASET_CREATE, PROJECT_DATA_VIEW),

                // Reads sent as POST
                post(priv + "/traces/search", PROJECT_DATA_VIEW),
                post(priv + "/traces/threads/search", PROJECT_DATA_VIEW),
                post(priv + "/traces/threads/retrieve", PROJECT_DATA_VIEW),
                post(priv + "/spans/search", PROJECT_DATA_VIEW),
                post(priv + "/workspaces/metrics/summaries", PROJECT_DATA_VIEW),
                post(priv + "/workspaces/metrics", PROJECT_DATA_VIEW),
                post(priv + "/workspaces/costs/summaries", PROJECT_DATA_VIEW),
                post(priv + "/workspaces/costs", PROJECT_DATA_VIEW),
                post(internal + "/analytics-queries", PROJECT_DATA_VIEW),
                post(internal + "/analytics-queries/projects/" + id, PROJECT_DATA_VIEW),

                // Per-user Ollie state
                new ProtectedEndpoint("PUT", priv + "/ollie/state",
                        Entity.entity(new byte[0], "application/gzip"), List.of(PROJECT_DATA_VIEW)),
                delete(priv + "/ollie/state", PROJECT_DATA_VIEW));
    }

    static Stream<Arguments> permissionDenials() {
        return ProtectedEndpoint.permissionDenials(protectedEndpoints());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("protectedEndpoints")
    @DisplayName("Endpoint passes exactly its required permissions to the auth endpoint")
    void endpointPassesExactlyItsRequiredPermissions(ProtectedEndpoint endpoint) {
        endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
    }

    @ParameterizedTest(name = "{0} without {1}")
    @MethodSource("permissionDenials")
    @DisplayName("Endpoint returns 403 when a required permission is denied")
    void endpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
            WorkspaceUserPermission deniedPermission) {
        endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
    }
}
