package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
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

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Service Toggles Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class ServiceTogglesResourceTest {

    private static final String USER = UUID.randomUUID().toString();

    private static final String API_KEY_ENABLED = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME_ENABLED = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID_ENABLED = UUID.randomUUID().toString();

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

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(CLICKHOUSE, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(List.of(
                                new CustomConfig("serviceToggles.ollieEnabled", "true"),
                                new CustomConfig("customCharts.enabled", "true")))
                        .build());
    }

    private String baseURI;
    private ClientSupport client;
    private OpikConfiguration opikConfig;

    @BeforeAll
    void setUpAll(ClientSupport client, OpikConfiguration opikConfig) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.opikConfig = opikConfig;

        ClientSupportUtils.config(client);

        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY_ENABLED, WORKSPACE_NAME_ENABLED,
                WORKSPACE_ID_ENABLED, USER);
    }

    @Test
    @DisplayName("custom_charts_enabled_for_workspace is true when Custom Charts is enabled")
    void getToggles__whenCustomChartsEnabled__thenReportsEnabled() {
        var expectedToggles = TestConfigUtils.loadConfigTest().getServiceToggles();
        expectedToggles.setOllieEnabled(true);

        try (var response = client.target("%s/v1/private/toggles/".formatted(baseURI))
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, API_KEY_ENABLED)
                .header(WORKSPACE_HEADER, WORKSPACE_NAME_ENABLED)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(200);
            var toggles = response.readEntity(JsonNode.class);
            assertThat(toggles)
                    .isEqualTo(JsonUtils.valueToTree(expectedToggles.withCustomChartsEnabledForWorkspace(true)));
            // The key the frontend reads.
            assertThat(toggles.get("custom_charts_enabled_for_workspace").asBoolean()).isTrue();
        }
    }

    static Stream<Arguments> judgeAlignmentWorkspaces() {
        return Stream.of(
                arguments(Set.of(), false),
                arguments(Set.of(UUID.randomUUID().toString()), false),
                arguments(Set.of(UUID.randomUUID().toString(), WORKSPACE_ID_ENABLED), true),
                arguments(Set.of("*"), true));
    }

    @ParameterizedTest
    @MethodSource("judgeAlignmentWorkspaces")
    @DisplayName("judge_alignment_enabled is true only when the caller's workspace, or every one, is listed")
    void getToggles__whenJudgeAlignmentWorkspacesListed__thenReportsCallerWorkspace(Set<String> enabledWorkspaces,
            boolean expected) {
        var configured = opikConfig.getJudgeAlignment().getEnabledWorkspaces();
        opikConfig.getJudgeAlignment().setEnabledWorkspaces(enabledWorkspaces);

        try (var response = client.target("%s/v1/private/toggles/".formatted(baseURI))
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, API_KEY_ENABLED)
                .header(WORKSPACE_HEADER, WORKSPACE_NAME_ENABLED)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(JsonNode.class).get("judge_alignment_enabled").asBoolean())
                    .isEqualTo(expected);
        } finally {
            opikConfig.getJudgeAlignment().setEnabledWorkspaces(configured);
        }
    }
}
