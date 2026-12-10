package com.comet.opik.infrastructure.health;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProductionOnlyScan;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.client.Entity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.module.GuiceyConfigurationInfo;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.MATRIX_PARAMETERS_RESPONSE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Is Alive Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class IsAliveE2ETest {

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private static final String TEST_VERSION = "2.4.1";

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(MYSQL, CLICKHOUSE, REDIS, ZOOKEEPER_CONTAINER).join();
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICKHOUSE, DATABASE_NAME);
        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(REDIS.getRedisURI())
                        .metadataVersion(TEST_VERSION)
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

    @Test
    @DisplayName("Should return 200 OK")
    void testIsAlive() {
        var actualResponse = callIsAliveAndAssertOk();

        var expectedResponse = IsAliveResource.IsAliveResponse.builder()
                .message("Healthy Server")
                .healthy(true)
                .build();
        assertThat(actualResponse).isEqualTo(expectedResponse);
    }

    @Test
    @DisplayName("Should return correct version")
    void testGetVersion() {
        var actualResponse = callGetVersionAndAssertOk();

        var expectedResponse = IsAliveResource.VersionResponse.builder().version(TEST_VERSION).build();
        assertThat(actualResponse).isEqualTo(expectedResponse);
    }

    @Test
    void appInstallsNoExtensionFromTheTestClasses(GuiceyConfigurationInfo info) {
        assumeTrue(ProductionOnlyScan.isEnabled(), "the scan includes the test classes");

        var testRoot = getClass().getProtectionDomain().getCodeSource().getLocation();
        assertThat(info.getExtensions())
                .noneMatch(extension -> extension.getProtectionDomain().getCodeSource().getLocation().equals(testRoot));
    }

    @Test
    void appStartLeavesNoThreadWithTheScanClassLoader() {
        assertThat(Thread.getAllStackTraces().keySet())
                .noneMatch(thread -> ProductionOnlyScan.isHidingTestClasses(thread.getContextClassLoader()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/is-alive;check=1/ping", "/is-alive/ping;check=1"})
    @DisplayName("Should return 404 when the path carries matrix parameters")
    void testIsAliveWithMatrixParameters(String path) {
        try (var response = client.target(baseURI + path)
                .request()
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(MATRIX_PARAMETERS_RESPONSE);
        }
    }

    @Test
    @DisplayName("The test client asks the server to close the connection after a request with a body")
    void testClientClosesTheConnectionAfterABody() {
        var target = client.target("%s/is-alive/ping".formatted(baseURI));
        try (var withBody = target.request().post(Entity.json("{}"));
                var withoutBody = target.request().get();
                var withOwnHeader = target.request().header(HttpHeaders.CONNECTION, "keep-alive")
                        .post(Entity.json("{}"))) {
            assertThat(withBody.getHeaderString(HttpHeaders.CONNECTION)).isEqualTo("close");
            assertThat(withoutBody.getHeaderString(HttpHeaders.CONNECTION)).isNotEqualTo("close");
            assertThat(withOwnHeader.getHeaderString(HttpHeaders.CONNECTION)).isNotEqualTo("close");
        }
    }

    private IsAliveResource.IsAliveResponse callIsAliveAndAssertOk() {
        try (var response = client.target("%s/is-alive/ping".formatted(baseURI))
                .request()
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(IsAliveResource.IsAliveResponse.class);
        }
    }

    private IsAliveResource.VersionResponse callGetVersionAndAssertOk() {
        try (var response = client.target("%s/is-alive/ver".formatted(baseURI))
                .request()
                .get()) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return response.readEntity(IsAliveResource.VersionResponse.class);
        }
    }
}
