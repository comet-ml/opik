package com.comet.opik.infrastructure;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.HealthCheckResourceClient;
import com.comet.opik.api.resources.utils.resources.HealthCheckResourceClient.HealthCheckResponse;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.fasterxml.jackson.databind.JsonNode;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.testing.DropwizardTestSupport;
import org.apache.hc.core5.http.HttpStatus;
import org.awaitility.Awaitility;
import org.eclipse.jetty.server.ServerConnector;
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

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HealthCheckIntegrationTest {

    private static final String READY = "READY";
    private static final String ALIVE = "ALIVE";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    {
        Startables.deepStart(MYSQL, CLICKHOUSE, REDIS, ZOOKEEPER_CONTAINER).join();
        // The v2 Client built by DatabaseAnalyticsFactory sets setDefaultDatabase("opik"), so
        // ClickHouse rejects every query — including the probe's SELECT 1 — with UNKNOWN_DATABASE
        // until that database exists. Run the analytics changelog up-front to create it.
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);
    }

    private TestDropwizardAppExtension newApp(List<CustomConfig> customConfigs) {
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICKHOUSE, ClickHouseContainerUtils.DATABASE_NAME);
        return TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(REDIS.getRedisURI())
                        .customConfigs(customConfigs)
                        .build());
    }

    /**
     * Default test-config: {@code serviceToggles.ollieEnabled} off. Covers the standard
     * health check HTTP surface (per-check + aggregate {@code all}). Opik-owned checks
     * (clickhouse, mysql, redis, clickhouse-readonly-freeform-sql, clickhouse-readonly-freeform-extended-sql)
     * are asserted individually;
     * Dropwizard-provided checks (db, deadlocks) only appear in the aggregate row.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class DefaultConfig {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of());

        private ClientSupport client;
        private String baseURI;
        private HealthCheckResourceClient healthCheckClient;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.client = client;
            this.baseURI = TestUtils.getBaseUrl(client);
            this.healthCheckClient = new HealthCheckResourceClient(client, baseURI);
            ClientSupportUtils.config(client);
        }

        private Stream<Arguments> healthCheckOk() {
            var clickHouseResponse = HealthCheckResponse.builder()
                    .name("clickhouse").healthy(true).critical(true).type(READY).build();
            // Toggle off in config-test → healthy without touching ClickHouse; non-critical so a
            // freeform-SQL issue never gates overall readiness.
            var clickhouseFreeformSqlResponse = HealthCheckResponse.builder()
                    .name("clickhouse-readonly-freeform-sql").healthy(true).critical(false).type(READY).build();
            // Same shape as the probe above, and healthy here for the same reason: config-test leaves
            // customCharts.enabled off, so it reports healthy without touching ClickHouse.
            var clickhouseFreeformExtendedSqlResponse = HealthCheckResponse.builder()
                    .name("clickhouse-readonly-freeform-extended-sql").healthy(true).critical(false).type(READY)
                    .build();
            // Healthy without touching ClickHouse while skill reviews are off, as for the probe above.
            var clickhouseCostIntelligenceSqlResponse = HealthCheckResponse.builder()
                    .name("clickhouse-readonly-cost-intelligence-sql").healthy(true).critical(false).type(READY)
                    .build();
            // Toggle off in config-test (databaseAnalytics.clusterHealthCheckEnabled / coldStorageDiskHealthCheckEnabled)
            // → healthy without touching ClickHouse. Critical when enabled, so listed critical here.
            var clickhouseClusterResponse = HealthCheckResponse.builder()
                    .name("clickhouse-cluster").healthy(true).critical(true).type(READY).build();
            var clickhouseColdStorageDiskResponse = HealthCheckResponse.builder()
                    .name("clickhouse-cold-storage-disk").healthy(true).critical(true).type(READY).build();
            // databaseAnalyticsDataModel.tracesDistributedWrapEnabled is false in config-test and the migrated
            // `traces` is a ReplicatedReplacingMergeTree, so flag and topology agree — the matching-config case, which has to
            // boot and report ready like any default install. Unlike the two probes above this one is not
            // toggle-gated, so it really does run its system.tables query here.
            var clickhouseTracesTopologyResponse = HealthCheckResponse.builder()
                    .name("clickhouse-traces-topology").healthy(true).critical(true).type(READY).build();
            // Same for the spans sibling: databaseAnalyticsDataModel.spansDistributedWrapEnabled is false in
            // config-test and the migrated `spans` is a ReplicatedReplacingMergeTree, so the two agree. Both topology probes
            // report here, which is the point of keeping them separate — a default install has to show one row per
            // cutover, since the two flip independently.
            var clickhouseSpansTopologyResponse = HealthCheckResponse.builder()
                    .name("clickhouse-spans-topology").healthy(true).critical(true).type(READY).build();
            var mysqlResponse = HealthCheckResponse.builder()
                    .name("mysql").healthy(true).critical(true).type(READY).build();
            var redisResponse = HealthCheckResponse.builder()
                    .name("redis").healthy(true).critical(true).type(READY).build();
            var dbResponse = HealthCheckResponse.builder()
                    .name("db").healthy(true).critical(true).type(READY).build();
            var deadlocks = HealthCheckResponse.builder()
                    .name("deadlocks").healthy(true).critical(true).type(ALIVE).build();
            // Always-on and independent of auth: the probe leases from the live shared pool against a fixed loopback
            // target and the connection failure there is ignored, so an alive pool reports healthy.
            var sharedHttpClientResponse = HealthCheckResponse.builder()
                    .name("shared_http_client").healthy(true).critical(true).type(ALIVE).build();
            var all = List.of(
                    clickHouseResponse,
                    clickhouseFreeformSqlResponse,
                    clickhouseFreeformExtendedSqlResponse,
                    clickhouseCostIntelligenceSqlResponse,
                    clickhouseClusterResponse,
                    clickhouseColdStorageDiskResponse,
                    clickhouseTracesTopologyResponse,
                    clickhouseSpansTopologyResponse,
                    mysqlResponse,
                    redisResponse,
                    dbResponse,
                    deadlocks,
                    sharedHttpClientResponse);
            return Stream.of(
                    arguments("clickhouse", List.of(clickHouseResponse)),
                    arguments("mysql", List.of(mysqlResponse)),
                    arguments("redis", List.of(redisResponse)),
                    arguments("clickhouse-readonly-freeform-sql", List.of(clickhouseFreeformSqlResponse)),
                    arguments("clickhouse-readonly-freeform-extended-sql",
                            List.of(clickhouseFreeformExtendedSqlResponse)),
                    arguments("clickhouse-readonly-cost-intelligence-sql",
                            List.of(clickhouseCostIntelligenceSqlResponse)),
                    arguments("clickhouse-cluster", List.of(clickhouseClusterResponse)),
                    arguments("clickhouse-cold-storage-disk", List.of(clickhouseColdStorageDiskResponse)),
                    arguments("clickhouse-traces-topology", List.of(clickhouseTracesTopologyResponse)),
                    arguments("clickhouse-spans-topology", List.of(clickhouseSpansTopologyResponse)),
                    arguments("shared_http_client", List.of(sharedHttpClientResponse)),
                    arguments("all", all));
        }

        @ParameterizedTest(name = "healthCheckOk - {0}")
        @MethodSource
        void healthCheckOk(String name, List<HealthCheckResponse> expectedResponse) {
            healthCheckClient.awaitHealthCheck(name, expectedResponse);
        }
    }

    /**
     * {@code serviceToggles.ollieEnabled} on. The production-shape Agent Insights
     * read-only user is provisioned globally on the test ClickHouse container (see
     * {@code src/test/resources/users.xml}, mirroring
     * {@code apps/opik-backend/provision_agent_insights_readonly_user.sh}), so the {@code
     * clickhouse-readonly-freeform-sql} probe actually runs against it. Without the {@code
     * newQuerySettings()} override in
     * {@link com.comet.opik.infrastructure.db.healthchecks.ClickHouseReadOnlyFreeFormSqlHealthCheck} the probe
     * is rejected with {@code Code: 164. DB::Exception: Cannot modify 'max_execution_time'
     * setting in readonly mode. (READONLY)}.
     */
    /** The ports the app's Jetty server listens on, one per connector. */
    private static List<Integer> listeningPorts(DropwizardTestSupport<?> support) {
        return Arrays.stream(support.getEnvironment().getApplicationContext().getServer().getConnectors())
                .map(connector -> ((ServerConnector) connector).getLocalPort())
                .toList();
    }

    /** By default the admin server runs beside the application, on its own port. */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class AdminServerEnabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of());

        @Test
        @DisplayName("the admin server answers on its own port")
        void theAdminServerAnswers(ClientSupport client, DropwizardTestSupport<?> support) {
            var expectedPorts = List.of(client.getPort(), client.getAdminPort());

            try (var response = client.targetAdmin("ping").request().get()) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
                assertThat(response.readEntity(String.class).trim()).isEqualTo("pong");
            }
            assertThat(listeningPorts(support)).containsExactlyInAnyOrderElementsOf(expectedPorts);
        }
    }

    /** With adminServer.enabled false, the application port is the only one listening; its health check answers. */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class AdminServerDisabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(
                List.of(new CustomConfig("adminServer.enabled", "false")));

        @Test
        @DisplayName("nothing listens on an admin port, and the application's health check still answers")
        void onlyTheApplicationListens(ClientSupport client, DropwizardTestSupport<?> support) {
            ClientSupportUtils.config(client);
            var healthCheckClient = new HealthCheckResourceClient(client, TestUtils.getBaseUrl(client));
            var expectedPorts = List.of(client.getPort());
            var expectedMysql = List.of(HealthCheckResponse.builder()
                    .name("mysql").healthy(true).critical(true).type(READY).build());

            healthCheckClient.awaitHealthCheck("mysql", expectedMysql);
            assertThat(listeningPorts(support)).isEqualTo(expectedPorts);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class AgentInsightsEnabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of(
                CustomConfig.builder().key("serviceToggles.ollieEnabled").value("true").build()));

        private ClientSupport client;
        private String baseURI;
        private HealthCheckResourceClient healthCheckClient;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.client = client;
            this.baseURI = TestUtils.getBaseUrl(client);
            this.healthCheckClient = new HealthCheckResourceClient(client, baseURI);
            ClientSupportUtils.config(client);
        }

        @Test
        void healthCheckOk() {
            var expected = HealthCheckResponse.builder()
                    .name("clickhouse-readonly-freeform-sql").healthy(true).critical(false).type(READY).build();

            healthCheckClient.awaitHealthCheck("clickhouse-readonly-freeform-sql", List.of(expected));
        }
    }

    /**
     * Both existence toggles on, so each probe runs its real {@code count()} query against the test
     * ClickHouse — exercising the end-to-end SQL path the unit tests mock out. The container's {@code
     * clickhouse.xml} defines a {@code cluster} remote_server (mirroring the deploy macros), so the
     * cluster probe finds it and reports healthy; there is no {@code cold_s3} disk, so that probe
     * reports unhealthy. Both are {@code critical: true}, so the per-check endpoint may return a
     * non-OK status while still carrying the JSON body.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class ExistenceChecksEnabled {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of(
                CustomConfig.builder()
                        .key("databaseAnalytics.clusterHealthCheckEnabled")
                        .value("true")
                        .build(),
                CustomConfig.builder()
                        .key("databaseAnalytics.coldStorageDiskHealthCheckEnabled")
                        .value("true")
                        .build()));

        private ClientSupport client;
        private String baseURI;
        private HealthCheckResourceClient healthCheckClient;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.client = client;
            this.baseURI = TestUtils.getBaseUrl(client);
            this.healthCheckClient = new HealthCheckResourceClient(client, baseURI);
            ClientSupportUtils.config(client);
        }

        private Stream<Arguments> healthCheckRunsAgainstClickHouse() {
            // Cluster 'cluster' is defined in the test container's clickhouse.xml → present → healthy.
            // Disk 'cold_s3' is not configured on the test container → absent → unhealthy.
            return Stream.of(
                    arguments("clickhouse-cluster", true),
                    arguments("clickhouse-cold-storage-disk", false));
        }

        @ParameterizedTest(name = "healthCheckRunsAgainstClickHouse - {0} -> healthy={1}")
        @MethodSource
        void healthCheckRunsAgainstClickHouse(String name, boolean healthy) {
            var expected = HealthCheckResponse.builder()
                    .name(name).healthy(healthy).critical(true).type(READY).build();

            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(healthCheckClient.readHealthCheck(name))
                            .containsExactlyInAnyOrderElementsOf(List.of(expected)));
        }
    }

    /**
     * The flag-on-without-the-wrap mismatch: {@code databaseAnalyticsDataModel.tracesDistributedWrapEnabled=true} over
     * a migrated {@code traces} that is still a {@code ReplicatedMergeTree}. That is a real, reachable
     * misconfiguration — an operator flips the flag but never applies the wrap — and every trace delete on such an
     * install fails with {@code UNKNOWN_TABLE} (60) because the DAO routes at a {@code traces_local} that does not
     * exist. The point of OPIK-7773 is that this shows up as a failed readiness probe at startup instead, so the app
     * is pulled from rotation before it serves traffic it cannot mutate.
     *
     * <p>Safe on the shared container: the probe only reads {@code system.tables}, so nothing here reshapes the
     * schema. The opposite mismatch needs a really wrapped {@code traces} and so lives in
     * {@code ClickHouseTracesTopologyReadinessTest}, on its own containers.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class TracesDistributedWrapEnabledWithoutTheWrap {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of(
                CustomConfig.builder()
                        .key("databaseAnalyticsDataModel.tracesDistributedWrapEnabled")
                        .value("true")
                        .build()));

        private ClientSupport client;
        private String baseURI;
        private HealthCheckResourceClient healthCheckClient;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.client = client;
            this.baseURI = TestUtils.getBaseUrl(client);
            this.healthCheckClient = new HealthCheckResourceClient(client, baseURI);
            ClientSupportUtils.config(client);
        }

        @Test
        void healthCheckFailsReadiness() {
            var expected = HealthCheckResponse.builder()
                    .name("clickhouse-traces-topology").healthy(false).critical(true).type(READY).build();

            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(healthCheckClient.readHealthCheck("clickhouse-traces-topology"))
                            .containsExactlyInAnyOrderElementsOf(List.of(expected)));
        }

        /**
         * The check is only worth having if it actually pulls the pod from rotation, so this asserts the aggregate
         * endpoint the Kubernetes readiness probe really hits — {@code /health-check?name=all&type=ready}, per the
         * chart's {@code component.backend.readinessProbe} — rather than just the per-check row above.
         */
        @Test
        void readinessProbeFailsWhileTheTopologyDisagreesWithTheFlag() {
            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> {
                        try (var response = client.target("%s/health-check?name=all&type=ready".formatted(baseURI))
                                .request()
                                .get()) {
                            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
                        }
                    });
        }
    }

    /**
     * The spans mirror of {@link TracesDistributedWrapEnabledWithoutTheWrap}:
     * {@code databaseAnalyticsDataModel.spansDistributedWrapEnabled=true} over a migrated {@code spans} that is still
     * a {@code ReplicatedMergeTree}. On spans the mismatch is quieter than on traces and so worth catching earlier —
     * spans have no standalone delete endpoint, so it surfaces as a failing trace-delete cascade or a retention sweep
     * that cannot clear anything, never on the operation that caused it (OPIK-8376).
     *
     * <p>The traces probe is asserted alongside to stay healthy: the spans flag must move only the spans probe, which
     * is what makes two probes over one shared implementation worth having.
     *
     * <p>Safe on the shared container: the probe only reads {@code system.tables}, so nothing here reshapes the
     * schema. The opposite mismatch needs a really wrapped {@code spans} and so lives in
     * {@code ClickHouseSpansTopologyReadinessTest}, on its own containers.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @ExtendWith(DropwizardAppExtensionProvider.class)
    class SpansDistributedWrapEnabledWithoutTheWrap {

        @RegisterApp
        private final TestDropwizardAppExtension app = newApp(List.of(
                CustomConfig.builder()
                        .key("databaseAnalyticsDataModel.spansDistributedWrapEnabled")
                        .value("true")
                        .build()));

        private ClientSupport client;
        private String baseURI;
        private HealthCheckResourceClient healthCheckClient;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.client = client;
            this.baseURI = TestUtils.getBaseUrl(client);
            this.healthCheckClient = new HealthCheckResourceClient(client, baseURI);
            ClientSupportUtils.config(client);
        }

        @Test
        void healthCheckFailsReadiness() {
            var expected = HealthCheckResponse.builder()
                    .name("clickhouse-spans-topology").healthy(false).critical(true).type(READY).build();

            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(healthCheckClient.readHealthCheck("clickhouse-spans-topology"))
                            .containsExactlyInAnyOrderElementsOf(List.of(expected)));
        }

        /**
         * The acceptance criterion the readiness endpoint cannot cover: the failure has to <b>name the flag and the
         * observed engine</b>, and {@code /health-check} carries only the verdict (name, healthy, critical, type).
         * The message reaches an operator on the admin connector's {@code /healthcheck}, so that is where it is
         * asserted — over a real ClickHouse, so the engine it names is the one the migrations actually create rather
         * than a fixture's idea of it. The unit test pins the full wording; this pins that it is reachable and true of
         * the live database.
         */
        @Test
        void theAdminEndpointCarriesTheMessageNamingTheFlagAndTheObservedEngine() {
            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> {
                        // Unhealthy checks make this endpoint answer 500 while still carrying the JSON body, so the
                        // status is deliberately not asserted.
                        try (var response = client.targetAdmin("/healthcheck").request().get()) {
                            var message = response.readEntity(JsonNode.class)
                                    .get("clickhouse-spans-topology")
                                    .get("message")
                                    .asText();

                            assertThat(message)
                                    .contains("databaseAnalyticsDataModel.spansDistributedWrapEnabled=true")
                                    .contains("ReplicatedReplacingMergeTree");
                        }
                    });
        }

        @Test
        void theTracesProbeIsUnaffectedByTheSpansFlag() {
            var expected = HealthCheckResponse.builder()
                    .name("clickhouse-traces-topology").healthy(true).critical(true).type(READY).build();

            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(healthCheckClient.readHealthCheck("clickhouse-traces-topology"))
                            .containsExactlyInAnyOrderElementsOf(List.of(expected)));
        }

        /**
         * The check is only worth having if it actually pulls the pod from rotation, so this asserts the aggregate
         * endpoint the Kubernetes readiness probe really hits — {@code /health-check?name=all&type=ready}, per the
         * chart's {@code component.backend.readinessProbe} — rather than just the per-check row above.
         */
        @Test
        void readinessProbeFailsWhileTheTopologyDisagreesWithTheFlag() {
            Awaitility.await()
                    .atMost(5, TimeUnit.SECONDS)
                    .untilAsserted(() -> {
                        try (var response = client.target("%s/health-check?name=all&type=ready".formatted(baseURI))
                                .request()
                                .get()) {
                            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_SERVICE_UNAVAILABLE);
                        }
                    });
        }
    }
}
