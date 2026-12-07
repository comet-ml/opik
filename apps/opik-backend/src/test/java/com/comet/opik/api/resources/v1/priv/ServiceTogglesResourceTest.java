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
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.junit.jupiter.api.AfterEach;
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

import java.util.List;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Service Toggles Resource Test")
class ServiceTogglesResourceTest {

    private static final String TOGGLES_URL_TEMPLATE = "%s/v1/private/toggles/";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockRuntime wireMock;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);
    }

    private TestDropwizardAppExtension newApp(WireMockRuntimeInfo cometRuntimeInfo, List<CustomConfig> customConfigs) {
        return TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(
                                ClickHouseContainerUtils.newDatabaseAnalyticsFactory(CLICKHOUSE, DATABASE_NAME))
                        .runtimeInfo(cometRuntimeInfo)
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(customConfigs)
                        .build());
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    @DisplayName("inside Comet, with authentication on")
    class InsideComet {

        private final String user = UUID.randomUUID().toString();
        private final String apiKey = UUID.randomUUID().toString();
        private final String workspaceName = UUID.randomUUID().toString();
        private final String workspaceId = UUID.randomUUID().toString();

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(wireMock.runtimeInfo(), List.of(
                new CustomConfig("serviceToggles.ollieEnabled", "true"),
                new CustomConfig("customCharts.enabled", "true")));

        private String baseURI;
        private ClientSupport client;
        private OpikConfiguration config;

        @BeforeAll
        void setUpAll(ClientSupport client, OpikConfiguration config) {
            this.baseURI = TestUtils.getBaseUrl(client);
            this.client = client;
            this.config = config;

            ClientSupportUtils.config(client);

            AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, user);
        }

        @AfterEach
        void tearDown() {
            config.getServiceToggles().setModelPricesEnabled(false);
        }

        @Test
        @DisplayName("custom_charts_enabled_for_workspace is true when Custom Charts is enabled")
        void getToggles__whenCustomChartsEnabled__thenReportsEnabled() {
            var expectedToggles = TestConfigUtils.loadConfigTest().getServiceToggles();
            expectedToggles.setOllieEnabled(true);

            var toggles = getToggles();

            assertThat(toggles)
                    .isEqualTo(JsonUtils.valueToTree(expectedToggles.withCustomChartsEnabledForWorkspace(true)));
            // The key the frontend reads.
            assertThat(toggles.get("custom_charts_enabled_for_workspace").asBoolean()).isTrue();
        }

        @Test
        @DisplayName("cost_center_enabled is false even with model prices on: Comet manages the organization's prices")
        void getToggles__whenModelPricesEnabled__thenCostCenterDisabled() {
            config.getServiceToggles().setModelPricesEnabled(true);
            var expectedToggles = TestConfigUtils.loadConfigTest().getServiceToggles();
            expectedToggles.setOllieEnabled(true);
            expectedToggles.setModelPricesEnabled(true);

            var toggles = getToggles();

            assertThat(toggles).isEqualTo(JsonUtils.valueToTree(expectedToggles
                    .withCustomChartsEnabledForWorkspace(true)
                    .withCostCenterEnabled(false)));
            assertThat(toggles.get("cost_center_enabled").asBoolean()).isFalse();
        }

        private JsonNode getToggles() {
            try (var response = client.target(TOGGLES_URL_TEMPLATE.formatted(baseURI))
                    .request(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(response.getStatus()).isEqualTo(200);
                return response.readEntity(JsonNode.class);
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    @DisplayName("self-hosted, with authentication off")
    class SelfHosted {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(null, List.of());

        private String baseURI;
        private ClientSupport client;
        private OpikConfiguration config;

        @BeforeAll
        void setUpAll(ClientSupport client, OpikConfiguration config) {
            this.baseURI = TestUtils.getBaseUrl(client);
            this.client = client;
            this.config = config;

            ClientSupportUtils.config(client);
        }

        @AfterEach
        void tearDown() {
            config.getServiceToggles().setModelPricesEnabled(false);
        }

        @ParameterizedTest(name = "model_prices_enabled: {0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("cost_center_enabled follows model_prices_enabled")
        void getToggles__whenSelfHosted__thenCostCenterFollowsModelPrices(boolean modelPricesEnabled) {
            config.getServiceToggles().setModelPricesEnabled(modelPricesEnabled);
            var expectedToggles = TestConfigUtils.loadConfigTest().getServiceToggles();
            expectedToggles.setModelPricesEnabled(modelPricesEnabled);

            try (var response = client.target(TOGGLES_URL_TEMPLATE.formatted(baseURI))
                    .request(MediaType.APPLICATION_JSON_TYPE)
                    .get()) {

                assertThat(response.getStatus()).isEqualTo(200);
                var toggles = response.readEntity(JsonNode.class);
                assertThat(toggles)
                        .isEqualTo(JsonUtils.valueToTree(expectedToggles.withCostCenterEnabled(modelPricesEnabled)));
                assertThat(toggles.get("cost_center_enabled").asBoolean()).isEqualTo(modelPricesEnabled);
            }
        }
    }
}
