package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Alert;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AlertResourceClient;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.podam.PodamFactoryUtils;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.core.Response;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Alerts Resource Test — webhook test rate limit")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class AlertResourceRateLimitTest {

    private static final String BUCKET = "webhookTest";
    private static final long WEBHOOK_TEST_LIMIT = 3L;
    // the general and workspace limits are high, so a 429 here can only come from the webhookTest bucket
    private static final long GENERAL_LIMIT = 1_000L;
    private static final long DURATION_IN_SECONDS = 60L;
    private static final String WEBHOOK_PATH = "/webhook";
    private static final String USER = UUID.randomUUID().toString();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    private final WireMockUtils.WireMockRuntime wireMock;

    {
        Startables.deepStart(REDIS, CLICKHOUSE_CONTAINER, MYSQL, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .rateLimitEnabled(true)
                        .limit(GENERAL_LIMIT)
                        .workspaceLimit(GENERAL_LIMIT)
                        .limitDurationInSeconds(DURATION_IN_SECONDS)
                        .customLimits(Map.of(BUCKET, new LimitConfig("Webhook-Test", "webhook_test",
                                WEBHOOK_TEST_LIMIT, DURATION_IN_SECONDS,
                                "You have exceeded the rate limit for alert webhook tests in this workspace.")))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private final WireMockServer webhookTarget = new WireMockServer(0);

    private AlertResourceClient alertResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        ClientSupportUtils.config(client);
        alertResourceClient = new AlertResourceClient(client);

        webhookTarget.start();
        webhookTarget.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
    }

    @AfterAll
    void tearDownAll() {
        webhookTarget.stop();
        wireMock.server().stop();
    }

    @Test
    @DisplayName("over the limit, webhook tests in that workspace get 429, never reach the target, and another workspace is unaffected")
    void webhookTestsOverTheLimitGet429PerWorkspace() {
        var limited = mockWorkspace();
        var other = mockWorkspace();
        var alert = alertTargeting("http://localhost:" + webhookTarget.port() + WEBHOOK_PATH);

        var limitedStatuses = callTestWebhook(alert, limited, WEBHOOK_TEST_LIMIT + 2);

        assertThat(limitedStatuses).containsExactly(
                HttpStatus.SC_OK, HttpStatus.SC_OK, HttpStatus.SC_OK,
                HttpStatus.SC_TOO_MANY_REQUESTS, HttpStatus.SC_TOO_MANY_REQUESTS);
        webhookTarget.verify((int) WEBHOOK_TEST_LIMIT, postRequestedFor(urlEqualTo(WEBHOOK_PATH)));

        assertThat(callTestWebhook(alert, other, 1)).containsExactly(HttpStatus.SC_OK);
    }

    private List<Integer> callTestWebhook(Alert alert, Workspace workspace, long times) {
        var statuses = new ArrayList<Integer>();
        for (int i = 0; i < times; i++) {
            try (Response response = alertResourceClient.testWebhookWithResponse(alert, workspace.apiKey(),
                    workspace.name())) {
                statuses.add(response.getStatus());
            }
        }
        return statuses;
    }

    private Alert alertTargeting(String url) {
        var alert = AlertResourceTest.generateAlert(factory);
        return alert.toBuilder()
                .webhook(alert.webhook().toBuilder().url(url).build())
                .build();
    }

    private Workspace mockWorkspace() {
        var workspace = new Workspace(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(), workspace.id(),
                USER);
        // the webhook payload carries the workspace name, which the sender looks up by id
        wireMock.server().stubFor(get(urlPathEqualTo("/internal/workspaces/workspace-name"))
                .withQueryParam("id", equalTo(workspace.id()))
                .willReturn(aResponse().withStatus(200).withBody(workspace.name())));
        return workspace;
    }

    private record Workspace(String apiKey, String name, String id) {
    }
}
