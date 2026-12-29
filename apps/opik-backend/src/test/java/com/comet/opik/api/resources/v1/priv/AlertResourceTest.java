package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Alert;
import com.comet.opik.api.AlertEventType;
import com.comet.opik.api.AlertTrigger;
import com.comet.opik.api.AlertTriggerConfig;
import com.comet.opik.api.AlertTriggerConfigType;
import com.comet.opik.api.AlertType;
import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.Guardrail;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.Project;
import com.comet.opik.api.Prompt;
import com.comet.opik.api.PromptVersion;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.Trace;
import com.comet.opik.api.Webhook;
import com.comet.opik.api.WebhookTestResult;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.events.webhooks.MetricsAlertPayload;
import com.comet.opik.api.events.webhooks.WebhookEvent;
import com.comet.opik.api.filter.AlertField;
import com.comet.opik.api.filter.AlertFilter;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.MySQLTextOrder;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.alerts.AlertAssertions;
import com.comet.opik.api.resources.utils.resources.AlertResourceClient;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.GuardrailsResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.PromptResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.v1.events.webhooks.pagerduty.PagerDutyWebhookPayload;
import com.comet.opik.api.resources.v1.events.webhooks.slack.SlackBlock;
import com.comet.opik.api.resources.v1.events.webhooks.slack.SlackWebhookPayload;
import com.comet.opik.api.resources.v1.jobs.AlertJob;
import com.comet.opik.api.resources.v1.jobs.MetricsAlertJob;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.GuardrailResult;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.alerts.AlertBucketService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jobs.GuiceJobManager;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.function.TriConsumer;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.hc.core5.http.HttpStatus;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.awaitility.Awaitility;
import org.eclipse.jetty.http.HttpHeader;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.impl.matchers.GroupMatcher;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.AlertEventType.PROMPT_COMMITTED;
import static com.comet.opik.api.AlertEventType.PROMPT_CREATED;
import static com.comet.opik.api.AlertEventType.PROMPT_DELETED;
import static com.comet.opik.api.AlertTriggerConfig.LEGACY_WINDOW_SECONDS_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.NAME_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.OPERATOR_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.PROJECT_IDS_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.THRESHOLD_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.WINDOW_CONFIG_KEY;
import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItemThread;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.v1.events.webhooks.WebhookHttpClient.BEARER_PREFIX;
import static com.comet.opik.api.resources.v1.events.webhooks.pagerduty.PagerDutyWebhookPayloadMapper.ROUTING_KEY_METADATA_KEY;
import static com.comet.opik.api.resources.v1.events.webhooks.slack.SlackWebhookPayloadMapper.BASE_URL_METADATA_KEY;
import static com.comet.opik.domain.ProjectService.DEFAULT_PROJECT;
import static com.comet.opik.infrastructure.EncryptionUtils.maskApiKey;
import static com.comet.opik.utils.NumberUtils.formatDecimal;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Alerts Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class AlertResourceTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE = UUID.randomUUID().toString();

    public static final String[] PROMPT_TRIGGER_PAYLOAD_IGNORED_FIELDS = {"latestVersion", "requestedVersion",
            "template", "metadata", "changeDescription", "type", "createdAt", "lastUpdatedAt", "versionCount"};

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

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                MYSQL.getJdbcUrl(), databaseAnalyticsFactory, wireMock.runtimeInfo(), REDIS.getRedisURI());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private static final IdGenerator idGenerator = TestIdGeneratorFactory.create();

    private AlertResourceClient alertResourceClient;
    private PromptResourceClient promptResourceClient;
    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private GuardrailsResourceClient guardrailsResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private ExperimentResourceClient experimentResourceClient;
    private GuiceJobManager jobManager;
    private AlertBucketService bucketService;

    @BeforeAll
    void setUpAll(ClientSupport client, GuiceJobManager jobManager, @Jit AlertBucketService bucketService) {
        this.jobManager = jobManager;
        this.bucketService = bucketService;
        String baseUrl = TestUtils.getBaseUrl(client);
        this.alertResourceClient = new AlertResourceClient(client);
        promptResourceClient = new PromptResourceClient(client, baseUrl, factory);
        projectResourceClient = new ProjectResourceClient(client, baseUrl, factory);
        traceResourceClient = new TraceResourceClient(client, baseUrl);
        spanResourceClient = new SpanResourceClient(client, baseUrl);
        guardrailsResourceClient = new GuardrailsResourceClient(client, baseUrl);
        datasetResourceClient = new DatasetResourceClient(client, baseUrl);
        experimentResourceClient = new ExperimentResourceClient(client, baseUrl, factory);

        ClientSupportUtils.config(client);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Test
    @DisplayName("the alert job is scheduled once, at the interval set in the config")
    void alertJobIsScheduledAtTheConfiguredInterval(OpikConfiguration config) throws SchedulerException {
        var scheduler = jobManager.getScheduler();
        var interval = config.getWebhook().getDebouncing().getAlertJobInterval().toMilliseconds();

        assertThat(scheduler.getTriggersOfJob(alertJobKey(scheduler)))
                .singleElement()
                .isInstanceOfSatisfying(SimpleTrigger.class,
                        trigger -> assertThat(trigger.getRepeatInterval()).isEqualTo(interval));
    }

    private JobKey alertJobKey(Scheduler scheduler) throws SchedulerException {
        var alertJobKeys = new ArrayList<JobKey>();
        for (var key : scheduler.getJobKeys(GroupMatcher.anyGroup())) {
            if (scheduler.getJobDetail(key).getJobClass() == AlertJob.class) {
                alertJobKeys.add(key);
            }
        }
        assertThat(alertJobKeys).hasSize(1);
        return alertJobKeys.getFirst();
    }

    /**
     * Sends the events with the alert job paused, and resumes it once all of them are in the alert's bucket and the
     * bucket is ready to process. The job then sends them in one webhook, however long the sending took.
     */
    private void sendInOneBucket(UUID alertId, int eventCount, Runnable sendEvents) throws SchedulerException {
        var scheduler = jobManager.getScheduler();
        var alertJobKey = alertJobKey(scheduler);
        scheduler.pauseJob(alertJobKey);
        try {
            sendEvents.run();
            Awaitility.await().untilAsserted(() -> assertThat(eventsReadyToProcess(alertId)).isEqualTo(eventCount));
        } finally {
            scheduler.resumeJob(alertJobKey);
        }
    }

    private int eventsReadyToProcess(UUID alertId) {
        return bucketService.getBucketsReadyToProcess()
                .filter(bucketKey -> bucketService.parseBucketKey(bucketKey)[0].equals(alertId.toString()))
                .flatMap(bucketService::getBucketData)
                .map(bucketData -> bucketData.eventIds().size())
                .reduce(0, Integer::sum)
                .block();
    }

    @Nested
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        @Test
        @DisplayName("Create alert returns 403 when ALERT_UPDATE permission is denied")
        void createAlertReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ALERT_UPDATE.getValue());

            var alert = Alert.builder()
                    .name("Test Alert: " + UUID.randomUUID())
                    .webhook(factory.manufacturePojo(Webhook.class).toBuilder()
                            .createdBy(null)
                            .createdAt(null)
                            .secretToken(UUID.randomUUID().toString())
                            .build())
                    .build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Delete alert batch returns 403 when ALERT_UPDATE permission is denied")
        void deleteAlertBatchReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ALERT_UPDATE.getValue());

            var batchDelete = BatchDelete.builder().ids(Set.of(UUID.randomUUID())).build();

            alertResourceClient.deleteAlertBatch(batchDelete, apiKey, workspaceName, HttpStatus.SC_FORBIDDEN);
        }

        @Test
        @DisplayName("Test webhook returns 403 when ALERT_UPDATE permission is denied")
        void testWebhookReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ALERT_UPDATE.getValue());

            var alert = Alert.builder()
                    .name("Test Alert: " + UUID.randomUUID())
                    .webhook(factory.manufacturePojo(Webhook.class).toBuilder()
                            .createdBy(null)
                            .createdAt(null)
                            .secretToken(UUID.randomUUID().toString())
                            .build())
                    .build();

            try (var response = alertResourceClient.testWebhookWithResponse(alert, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }
    }

    @Nested
    @DisplayName("Create Alert:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateAlert {

        @Test
        @DisplayName("Success: should create alert with all fields")
        void createAlert() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            assertThat(alertId).isNotNull();
            assertThat(alertId.version()).isEqualTo(7);
        }

        @Test
        @DisplayName("Success: should create alert with minimal required fields")
        void createAlert__whenMinimalFields__thenCreateAlert() {
            var mock = prepareMockWorkspace();

            var alert = Alert.builder()
                    .name("Test Alert: " + UUID.randomUUID())
                    .webhook(factory.manufacturePojo(Webhook.class).toBuilder()
                            .createdBy(null)
                            .createdAt(null)
                            .secretToken(UUID.randomUUID().toString())
                            .build())
                    .build();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            assertThat(alertId).isNotNull();
            assertThat(alertId.version()).isEqualTo(7);
        }

        @Test
        @DisplayName("Success: should create alert with enabled null (defaults to true)")
        void createAlert__whenEnabledIsNull__thenCreateAlert() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert().toBuilder()
                    .enabled(null)
                    .build();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            assertThat(alertId).isNotNull();
            assertThat(alertId.version()).isEqualTo(7);
        }

        @Test
        @DisplayName("when alert id already exists, then return conflict")
        void createAlert__whenAlertIdAlreadyExists__thenReturnConflict() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert();

            // Create first alert
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Try to create alert with same id
            try (var actualResponse = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_CONFLICT,
                                "Alert already exists"));
            }
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when alert is invalid, then return validation error")
        void createAlert__whenAlertIsInvalid__thenReturnValidationError(Alert alert, int expectedStatusCode,
                Object expectedBody, Class<?> expectedResponseClass) {

            var mock = prepareMockWorkspace();

            try (var actualResponse = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatusCode);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualBody = actualResponse.readEntity(expectedResponseClass);
                assertThat(actualBody).isEqualTo(expectedBody);
            }
        }

        Stream<Arguments> createAlert__whenAlertIsInvalid__thenReturnValidationError() {
            return Stream.of(
                    // Name validation
                    arguments(
                            generateAlert().toBuilder().name(null).build(),
                            422,
                            new ErrorMessage(List.of("Alert name is required")),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder().name("").build(),
                            422,
                            new ErrorMessage(List.of("Alert name is required")),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder().name("   ").build(),
                            422,
                            new ErrorMessage(List.of("Alert name is required")),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder().name("a".repeat(256)).build(),
                            422,
                            new ErrorMessage(List.of("name size must be between 0 and 255")),
                            ErrorMessage.class),

                    // WebhookId validation
                    arguments(
                            generateAlert().toBuilder().webhook(null).build(),
                            422,
                            new ErrorMessage(List.of("webhook must not be null")),
                            ErrorMessage.class),

                    // Custom fields validation
                    arguments(
                            generateAlert().toBuilder().customFields(IntStream.rangeClosed(0, Alert.MAX_CUSTOM_FIELDS)
                                    .boxed()
                                    .collect(Collectors.toMap(i -> "key-" + i, i -> "value"))).build(),
                            422,
                            new ErrorMessage(List.of("customFields size must be between 0 and 20")),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder().customFields(Map.of("impact", " ")).build(),
                            422,
                            new ErrorMessage(List.of("customFields[impact].<map value> must not be blank")),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder()
                                    .customFields(Map.of("k".repeat(Alert.MAX_CUSTOM_FIELD_KEY_LENGTH + 1), "1"))
                                    .build(),
                            422,
                            new ErrorMessage(List.of("customFields<K>[%s].<map key> size must be between 0 and 64"
                                    .formatted("k".repeat(Alert.MAX_CUSTOM_FIELD_KEY_LENGTH + 1)))),
                            ErrorMessage.class),
                    arguments(
                            generateAlert().toBuilder()
                                    .customFields(
                                            Map.of("impact", "1", "alertId", "x", "payload", "y", "max_retries", "z"))
                                    .build(),
                            HttpStatus.SC_BAD_REQUEST,
                            new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                                    "'custom_fields' keys [alertId, max_retries, payload] are reserved by the alert event payload, use different keys"),
                            io.dropwizard.jersey.errors.ErrorMessage.class),

                    // Invalid UUID version
                    arguments(
                            generateAlert().toBuilder().id(UUID.randomUUID()).build(),
                            HttpStatus.SC_BAD_REQUEST,
                            new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                                    "Invalid UUID for id", "Alert id must be a version 7 UUID"),
                            io.dropwizard.jersey.errors.ErrorMessage.class));
        }

        @Test
        @DisplayName("when malformed JSON, then return bad request")
        void createAlert__whenMalformedJson__thenReturnBadRequest() {
            var mock = prepareMockWorkspace();

            String malformedJson = "{ \"name\": \"test\", \"invalid\": }";

            try (var actualResponse = alertResourceClient.createAlertWithResponse(malformedJson, mock.getLeft(),
                    mock.getRight())) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(actualResponse.hasEntity()).isTrue();
            }
        }

        @Test
        @DisplayName("Success: should round-trip group_index on trigger configs")
        void createAlert__whenGroupIndexedConfigs__thenRoundTrips() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert();
            var trigger = feedbackScoreTriggerWithGroups(
                    AlertEventType.TRACE_FEEDBACK_SCORE, null,
                    List.of(
                            new GroupedScoreSpec(0, "hallucination", "0.7", "3600",
                                    MetricsAlertJob.Operator.GREATER_THAN),
                            new GroupedScoreSpec(0, "answer_relevance", "0.5", "3600",
                                    MetricsAlertJob.Operator.LESS_THAN),
                            new GroupedScoreSpec(1, "faithfulness", "0.8", "3600",
                                    MetricsAlertJob.Operator.GREATER_THAN)));
            alert = alert.toBuilder().triggers(List.of(trigger)).build();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var fetched = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var fetchedConfigs = fetched.triggers().getFirst().triggerConfigs();
            assertThat(fetchedConfigs).hasSize(3);
            assertThat(fetchedConfigs)
                    .extracting(AlertTriggerConfig::groupIndex)
                    .containsExactlyInAnyOrder(0, 0, 1);
        }

        @Test
        @DisplayName("when group_index is negative, then return bad request")
        void createAlert__whenGroupIndexNegative__thenReturnBadRequest() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert();
            var trigger = feedbackScoreTriggerWithGroups(
                    AlertEventType.TRACE_FEEDBACK_SCORE, null,
                    List.of(new GroupedScoreSpec(-1, "quality", "0.5", "3600",
                            MetricsAlertJob.Operator.LESS_THAN)));
            alert = alert.toBuilder().triggers(List.of(trigger)).build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }
        }

        @Test
        @DisplayName("when group_index set on scope:project, then return bad request")
        void createAlert__whenGroupIndexOnScopeProject__thenReturnBadRequest() {
            var mock = prepareMockWorkspace();

            var scopeWithGroup = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .groupIndex(0)
                    .configValue(Map.of(PROJECT_IDS_CONFIG_KEY,
                            JsonUtils.writeValueAsString(Set.of(UUID.randomUUID()))))
                    .build();
            var threshold = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .groupIndex(0)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, "0.5",
                            WINDOW_CONFIG_KEY, "3600",
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
            var trigger = AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                    .triggerConfigs(List.of(threshold, scopeWithGroup))
                    .build();

            var alert = generateAlert().toBuilder().triggers(List.of(trigger)).build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }
        }
    }

    // Own nested class rather than more methods on Create Alert: adding cases there reorders that class and
    // a sibling then fails on state it had seeded, unrelated to any of this.
    @Nested
    @DisplayName("Threshold Config Validation:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThresholdConfigValidation {

        // One workspace for the class: every case here is rejected before anything is persisted, so there is
        // nothing to isolate, and minting one per case only churns WireMock stubs for no benefit.
        private Pair<String, String> mock;

        @BeforeAll
        void setUp() {
            mock = prepareMockWorkspace();
        }

        @Test
        @DisplayName("when a threshold config has no window, then return bad request")
        void createAlert__whenThresholdConfigHasNoWindow__thenReturnBadRequest() {
            // Such an alert used to persist and then fail on every run of MetricsAlertJob, so its owner had
            // an alert that simply never fired and was never told why.
            var threshold = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, "0.5",
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
            var trigger = AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                    .triggerConfigs(List.of(threshold))
                    .build();

            var alert = generateAlert().toBuilder().triggers(List.of(trigger)).build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class)
                        .getMessage()).contains("'%s'".formatted(WINDOW_CONFIG_KEY));
            }
        }

        @Test
        @DisplayName("when a threshold config has no threshold, then return bad request")
        void createAlert__whenThresholdConfigHasNoThreshold__thenReturnBadRequest() {
            var threshold = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            WINDOW_CONFIG_KEY, "3600",
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
            var trigger = AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                    .triggerConfigs(List.of(threshold))
                    .build();

            var alert = generateAlert().toBuilder().triggers(List.of(trigger)).build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class)
                        .getMessage()).contains("'%s'".formatted(THRESHOLD_CONFIG_KEY));
            }
        }

        @ParameterizedTest
        @MethodSource("unusableThresholdConfigValues")
        @DisplayName("when a threshold config value cannot be used, then return bad request")
        void createAlert__whenThresholdConfigValueUnusable__thenReturnBadRequest(String scenario,
                String threshold, String window, String expectedKey) {
            // Present is not usable: each of these parses fine as a string and then throws inside
            // MetricsAlertJob on every run, which is the same silent never-fires as a missing key.
            var config = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, threshold,
                            WINDOW_CONFIG_KEY, window,
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
            var trigger = AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                    .triggerConfigs(List.of(config))
                    .build();

            var alert = generateAlert().toBuilder().triggers(List.of(trigger)).build();

            try (var response = alertResourceClient.createAlertWithResponse(alert, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatusInfo().getStatusCode()).as(scenario)
                        .isEqualTo(HttpStatus.SC_BAD_REQUEST);
                // Status alone would pass on any unrelated rejection of a generated alert, which is what
                // this is meant to catch. Pin the key the message names.
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                        .as(scenario)
                        .contains("'%s'".formatted(expectedKey));
            }
        }

        @Test
        @DisplayName("when an update is invalid, then reject it and leave the stored alert untouched")
        void updateAlert__whenThresholdConfigInvalid__thenRejectAndLeaveAlertUnchanged() {
            // An update is a full replacement: the existing alert and its configs are deleted and re-saved
            // in one transaction. If validation ever ran inside that transaction rather than before it, a
            // rejected payload would take the stored alert with it.
            var valid = generateAlert().toBuilder()
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                            .triggerConfigs(List.of(thresholdConfig("0.5", "3600")))
                            .build()))
                    .build();

            var alertId = alertResourceClient.createAlert(valid, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);
            var stored = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var invalid = valid.toBuilder()
                    .id(alertId)
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                            .triggerConfigs(List.of(thresholdConfig("0.5", "not-a-number")))
                            .build()))
                    .build();

            alertResourceClient.updateAlert(alertId, invalid, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);

            var afterwards = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            assertThat(afterwards.triggers()).hasSameSizeAs(stored.triggers());
            assertThat(afterwards.triggers().getFirst().triggerConfigs())
                    .as("a rejected full replacement must not destroy the configs it failed to replace")
                    .hasSameSizeAs(stored.triggers().getFirst().triggerConfigs());
            assertThat(afterwards.triggers().getFirst().triggerConfigs().getFirst().configValue())
                    .containsEntry(WINDOW_CONFIG_KEY, "3600");
        }

        @Test
        @DisplayName("when a config is sent with only the legacy window key, then it is stored normalized")
        void createAlert__whenLegacyWindowKeyOnly__thenStoredNormalized() {
            // Validation reads the legacy key, so such a payload is accepted. Persisting it as sent would
            // write the old spelling back and keep the migration alive forever.
            var config = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, "0.5",
                            LEGACY_WINDOW_SECONDS_CONFIG_KEY, "900",
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
            var alert = generateAlert().toBuilder()
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                            .triggerConfigs(List.of(config))
                            .build()))
                    .build();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var stored = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            assertThat(stored.triggers().getFirst().triggerConfigs().getFirst().configValue())
                    .as("the alerts editor reads only the current key, and drops a config it cannot read")
                    .containsEntry(WINDOW_CONFIG_KEY, "900");
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("operatorValidationByEventType")
        @DisplayName("update applies the same operator gating as create")
        void updateAlert__operatorValidationIsScopedToTheEventTypesThatUseIt(
                String name, AlertEventType eventType, String operator, int expectedCreateStatus,
                int expectedUpdateStatus) {
            // validateThresholdConfigs runs on both paths, so the gating has to hold on both; an update is a
            // full replacement and could regress independently of create.
            var valid = generateAlert().toBuilder()
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                            .triggerConfigs(List.of(thresholdConfig("0.5", "3600")))
                            .build()))
                    .build();
            var alertId = alertResourceClient.createAlert(valid, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var replacement = valid.toBuilder()
                    .id(alertId)
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(eventType)
                            .triggerConfigs(List.of(operatorConfig(eventType, operator)))
                            .build()))
                    .build();

            alertResourceClient.updateAlert(alertId, replacement, mock.getLeft(), mock.getRight(),
                    expectedUpdateStatus);
        }

        private AlertTriggerConfig operatorConfig(AlertEventType eventType, String operator) {
            var configValue = new HashMap<String, String>();
            configValue.put(THRESHOLD_CONFIG_KEY, "0.5");
            configValue.put(WINDOW_CONFIG_KEY, "900");
            configValue.put(OPERATOR_CONFIG_KEY, operator);
            if (eventType == AlertEventType.TRACE_FEEDBACK_SCORE
                    || eventType == AlertEventType.TRACE_THREAD_FEEDBACK_SCORE) {
                configValue.put(NAME_CONFIG_KEY, "quality");
            }
            return AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.thresholdTypeFor(eventType).orElseThrow())
                    .configValue(configValue)
                    .build();
        }

        @Test
        @DisplayName("when a config is sent with the enum-name operator, then it is stored as the symbol")
        void createAlert__whenOperatorIsTheEnumName__thenStoredNormalized() {
            // The mirror of the legacy-window case above, and the reason this PR exists: the alerts editor
            // reads anything that is not exactly "<" as ">", so a stored "less_than" showed the opposite
            // comparison and was written back as ">" on the next save.
            var config = AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, "0.5",
                            WINDOW_CONFIG_KEY, "900",
                            OPERATOR_CONFIG_KEY, "less_than"))
                    .build();
            var alert = generateAlert().toBuilder()
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_FEEDBACK_SCORE)
                            .triggerConfigs(List.of(config))
                            .build()))
                    .build();

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var stored = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            assertThat(stored.triggers().getFirst().triggerConfigs().getFirst().configValue())
                    .containsEntry(OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue());
        }

        static Stream<Arguments> operatorValidationByEventType() {
            return Stream.of(
                    // MetricsAlertJob reads the operator only for the feedback-score event types, so an
                    // unrecognised value there is the silent never-fires this validation exists to prevent.
                    // Create and update are separate columns rather than one derived from the other: they are
                    // two endpoint contracts, and their success statuses differ (201 vs 204).
                    Arguments.arguments("unknown operator on trace feedback score",
                            AlertEventType.TRACE_FEEDBACK_SCORE, "sideways",
                            HttpStatus.SC_BAD_REQUEST, HttpStatus.SC_BAD_REQUEST),
                    Arguments.arguments("blank operator on trace feedback score",
                            AlertEventType.TRACE_FEEDBACK_SCORE, "   ",
                            HttpStatus.SC_BAD_REQUEST, HttpStatus.SC_BAD_REQUEST),
                    Arguments.arguments("unknown operator on trace thread feedback score",
                            AlertEventType.TRACE_THREAD_FEEDBACK_SCORE, "sideways",
                            HttpStatus.SC_BAD_REQUEST, HttpStatus.SC_BAD_REQUEST),
                    // Everywhere else the job hardcodes GREATER_THAN and never reads the stored value, so
                    // rejecting it would 400 released clients over a field that has never had any effect.
                    Arguments.arguments("inert operator on cost", AlertEventType.TRACE_COST, "sideways",
                            HttpStatus.SC_CREATED, HttpStatus.SC_NO_CONTENT),
                    Arguments.arguments("inert operator on latency", AlertEventType.TRACE_LATENCY, "sideways",
                            HttpStatus.SC_CREATED, HttpStatus.SC_NO_CONTENT),
                    Arguments.arguments("inert operator on errors", AlertEventType.TRACE_ERRORS, "sideways",
                            HttpStatus.SC_CREATED, HttpStatus.SC_NO_CONTENT));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("operatorValidationByEventType")
        @DisplayName("operator validation applies only where the job reads the operator")
        void createAlert__operatorValidationIsScopedToTheEventTypesThatUseIt(
                String name, AlertEventType eventType, String operator, int expectedCreateStatus,
                int expectedUpdateStatus) {
            // Each of the two tests reads its own status column; the other is unused here by design.
            var alert = generateAlert().toBuilder()
                    .triggers(List.of(AlertTrigger.builder()
                            .eventType(eventType)
                            .triggerConfigs(List.of(operatorConfig(eventType, operator)))
                            .build()))
                    .build();

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), expectedCreateStatus);
        }

        private AlertTriggerConfig thresholdConfig(String threshold, String window) {
            return AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                    .configValue(Map.of(
                            NAME_CONFIG_KEY, "quality",
                            THRESHOLD_CONFIG_KEY, threshold,
                            WINDOW_CONFIG_KEY, window,
                            OPERATOR_CONFIG_KEY, MetricsAlertJob.Operator.LESS_THAN.getValue()))
                    .build();
        }

        static Stream<Arguments> unusableThresholdConfigValues() {
            return Stream.of(
                    Arguments.arguments("threshold is not a number", "not-a-number", "3600",
                            THRESHOLD_CONFIG_KEY),
                    Arguments.arguments("window is not a number", "0.5", "half an hour", WINDOW_CONFIG_KEY),
                    Arguments.arguments("window is zero", "0.5", "0", WINDOW_CONFIG_KEY),
                    Arguments.arguments("window is negative", "0.5", "-900", WINDOW_CONFIG_KEY));
        }
    }

    @Nested
    @DisplayName("Get Alert By ID:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetAlertById {

        @Test
        @DisplayName("Success: should get alert by id")
        void getAlertById() {
            var mock = prepareMockWorkspace();

            // Create an alert first
            var alert = generateAlert();
            var createdAlertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var actualAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            compareAlerts(alert, actualAlert, true);
        }

        @Test
        @DisplayName("when alert does not exist, then return not found")
        void getAlertById__whenAlertDoesNotExist__thenReturnNotFound() {
            var mock = prepareMockWorkspace();

            UUID nonExistentId = UUID.randomUUID();

            alertResourceClient.getAlertById(nonExistentId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("Update Alert:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateAlert {

        @Test
        @DisplayName("Success: should update alert with all fields")
        void updateAlert() {
            var mock = prepareMockWorkspace();

            // Create an alert first
            var originalAlert = generateAlert();
            var createdAlertId = alertResourceClient.createAlert(originalAlert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var actualAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var updatedAlert = generateAlertUpdate(actualAlert);

            alertResourceClient.updateAlert(createdAlertId, updatedAlert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);

            // Verify the update
            var actualUpdatedAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            compareAlerts(updatedAlert, actualUpdatedAlert, true);
        }

        @Test
        @DisplayName("when custom fields are changed or cleared, then the stored alert reflects it")
        void updateAlert__whenCustomFieldsChangedOrCleared__thenStored() {
            var mock = prepareMockWorkspace();

            var alertId = alertResourceClient.createAlert(
                    generateAlert().toBuilder().customFields(Map.of("urgency", "3")).build(),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);
            var created = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            assertThat(created.customFields()).isEqualTo(Map.of("urgency", "3"));

            alertResourceClient.updateAlert(alertId,
                    generateAlertUpdate(created).toBuilder().customFields(Map.of("urgency", "1", "level", "Error"))
                            .build(),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);
            var updated = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            assertThat(updated.customFields()).isEqualTo(Map.of("urgency", "1", "level", "Error"));

            alertResourceClient.updateAlert(alertId,
                    generateAlertUpdate(updated).toBuilder().customFields(null).build(),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);
            var cleared = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            assertThat(cleared.customFields()).isNull();
        }

        @Test
        @DisplayName("when alert does not exist, then return not found")
        void updateAlert__whenAlertDoesNotExist__thenReturnNotFound() {
            var mock = prepareMockWorkspace();

            UUID nonExistentId = UUID.randomUUID();
            var alert = generateAlert().toBuilder()
                    .id(nonExistentId)
                    .build();

            alertResourceClient.updateAlert(nonExistentId, alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("when update has no SCOPE_PROJECT trigger configs, then project_id is updated")
        void updateAlert__whenNoScopeProjectTriggers__thenProjectIdIsUpdated() {
            var mock = prepareMockWorkspace();

            UUID projectAId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());
            UUID projectBId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());

            var original = generateAlertForProject(projectAId);
            var createdAlertId = alertResourceClient.createAlert(original, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var actualAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var updateBase = generateAlertUpdate(actualAlert);
            var updatedTriggers = updateBase.triggers().stream()
                    .map(t -> stripScopeProjectConfigs(t))
                    .toList();
            var updated = updateBase.toBuilder().projectId(projectBId).triggers(updatedTriggers).build();
            alertResourceClient.updateAlert(createdAlertId, updated, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);

            var result = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            compareAlerts(updated, result, true);
        }

        @Test
        @DisplayName("when update has SCOPE_PROJECT trigger configs and no project_id, then project_id is null")
        void updateAlert__whenScopeProjectTriggersAndNoProjectId__thenProjectIdIsNull() {
            var mock = prepareMockWorkspace();

            UUID projectAId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());
            UUID scopedProjectId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());

            var original = generateAlertForProject(projectAId);
            var createdAlertId = alertResourceClient.createAlert(original, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var actualAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var scopeProjectConfig = AlertTriggerConfig.builder()
                    .id(factory.manufacturePojo(UUID.class))
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .configValue(Map.of(PROJECT_IDS_CONFIG_KEY, JsonUtils.writeValueAsString(Set.of(scopedProjectId))))
                    .build();

            var triggerWithScope = actualAlert.triggers().getFirst().toBuilder()
                    .triggerConfigs(List.of(scopeProjectConfig))
                    .createdBy(null)
                    .createdAt(null)
                    .build();

            var updated = generateAlertUpdate(actualAlert).toBuilder()
                    .projectId(null)
                    .triggers(List.of(triggerWithScope))
                    .build();

            alertResourceClient.updateAlert(createdAlertId, updated, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);

            var result = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            compareAlerts(updated, result, true);
        }

        @Test
        @DisplayName("when update has both project_id and SCOPE_PROJECT trigger configs, then return bad request")
        void updateAlert__whenProjectIdAndScopeProjectTriggersBothPresent__thenReturnBadRequest() {
            var mock = prepareMockWorkspace();

            UUID projectAId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());
            UUID projectBId = projectResourceClient.createProject(RandomStringUtils.randomAlphabetic(10),
                    mock.getLeft(), mock.getRight());

            var original = generateAlertForProject(projectAId);
            var createdAlertId = alertResourceClient.createAlert(original, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            var actualAlert = alertResourceClient.getAlertById(createdAlertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);

            var scopeProjectConfig = AlertTriggerConfig.builder()
                    .id(factory.manufacturePojo(UUID.class))
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .configValue(Map.of(PROJECT_IDS_CONFIG_KEY, JsonUtils.writeValueAsString(Set.of(projectBId))))
                    .build();

            var triggerWithScope = actualAlert.triggers().getFirst().toBuilder()
                    .triggerConfigs(List.of(scopeProjectConfig))
                    .createdBy(null)
                    .createdAt(null)
                    .build();

            var updated = generateAlertUpdate(actualAlert).toBuilder()
                    .projectId(projectBId)
                    .triggers(List.of(triggerWithScope))
                    .build();

            alertResourceClient.updateAlert(createdAlertId, updated, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);
        }

    }

    @Nested
    @DisplayName("Find Alerts:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindAlerts {

        @Test
        @DisplayName("Success: should find alerts")
        void findAlerts() {
            var mock = prepareMockWorkspace();

            var alert = generateAlert();
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            List<Alert> expectedAlerts = List.of(alert);

            findAlertsAndAssertPage(expectedAlerts, mock.getLeft(), mock.getRight(), expectedAlerts.size(), 1, null,
                    null, true);
        }

        @Test
        @DisplayName("when fetch alerts, then return alerts sorted by creation time")
        void findAlerts__whenFetchAlerts__thenReturnAlertsSortedByCreationTime() {
            var mock = prepareMockWorkspace();

            var alerts = PodamFactoryUtils.manufacturePojoList(factory, Alert.class).stream()
                    .map(alert -> generateAlert())
                    .toList();

            alerts.forEach(alert -> alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED));

            List<Alert> expectedAlerts = alerts.reversed();

            findAlertsAndAssertPage(expectedAlerts, mock.getLeft(), mock.getRight(), expectedAlerts.size(), 1, null,
                    null, true);
        }

        @Test
        @DisplayName("when fetch alerts using pagination, then return alerts paginated")
        void findAlerts__whenFetchAlertsUsingPagination__thenReturnAlertsPaginated() {
            var mock = prepareMockWorkspace();

            var alerts = IntStream.range(0, 20)
                    .mapToObj(i -> generateAlert())
                    .toList();

            alerts.forEach(alert -> alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED));

            List<Alert> alertPage1 = alerts.reversed().subList(0, 10);
            List<Alert> alertPage2 = alerts.reversed().subList(10, 20);

            findAlertsAndAssertPage(alertPage1, mock.getLeft(), mock.getRight(), alerts.size(), 1, null, null, true);
            findAlertsAndAssertPage(alertPage2, mock.getLeft(), mock.getRight(), alerts.size(), 2, null, null, true);
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when sorting alerts by valid fields, then return sorted alerts")
        void findAlerts__whenSortingByValidFields__thenReturnAlertsSorted(Comparator<Alert> comparator,
                SortingField sorting) {
            var mock = prepareMockWorkspace();

            List<Alert> expectedAlerts = IntStream.range(0, 5)
                    .mapToObj(i -> generateAlert())
                    .map(alert -> {
                        var id = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                                HttpStatus.SC_CREATED);
                        return alertResourceClient.getAlertById(id, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
                    })
                    .sorted(comparator)
                    .toList();

            findAlertsAndAssertPage(expectedAlerts, mock.getLeft(), mock.getRight(), expectedAlerts.size(), 1,
                    List.of(sorting), null, false);
        }

        private Stream<Arguments> findAlerts__whenSortingByValidFields__thenReturnAlertsSorted() {
            // Comparators for all sortable fields
            Comparator<Alert> idComparator = Comparator.comparing(Alert::id);
            Comparator<Alert> nameComparator = Comparator.comparing(Alert::name, MySQLTextOrder.TEXT);
            Comparator<Alert> createdAtComparator = Comparator.comparing(Alert::createdAt);
            Comparator<Alert> lastUpdatedAtComparator = Comparator.comparing(Alert::lastUpdatedAt);
            Comparator<Alert> createdByComparator = Comparator.comparing(Alert::createdBy,
                    String.CASE_INSENSITIVE_ORDER);
            Comparator<Alert> lastUpdatedByComparator = Comparator.comparing(Alert::lastUpdatedBy,
                    String.CASE_INSENSITIVE_ORDER);
            Comparator<Alert> webhookUrlComparator = Comparator
                    .comparing(alert -> alert.webhook().url(), MySQLTextOrder.TEXT);
            Comparator<Alert> webhookSecretTokenComparator = Comparator
                    .comparing(alert -> alert.webhook().secretToken(), String.CASE_INSENSITIVE_ORDER);

            return Stream.of(
                    // ID field sorting
                    Arguments.of(
                            idComparator,
                            SortingField.builder().field(SortableFields.ID).direction(Direction.ASC).build()),
                    Arguments.of(
                            idComparator.reversed(),
                            SortingField.builder().field(SortableFields.ID).direction(Direction.DESC).build()),

                    // NAME field sorting
                    Arguments.of(
                            nameComparator,
                            SortingField.builder().field(SortableFields.NAME).direction(Direction.ASC).build()),
                    Arguments.of(
                            nameComparator.reversed(),
                            SortingField.builder().field(SortableFields.NAME).direction(Direction.DESC).build()),

                    // CREATED_AT field sorting
                    Arguments.of(
                            createdAtComparator,
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.ASC).build()),
                    Arguments.of(
                            createdAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.DESC).build()),

                    // LAST_UPDATED_AT field sorting
                    Arguments.of(
                            lastUpdatedAtComparator,
                            SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.ASC)
                                    .build()),
                    Arguments.of(
                            lastUpdatedAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.DESC)
                                    .build()),

                    // CREATED_BY field sorting
                    Arguments.of(
                            createdByComparator.thenComparing(Alert::lastUpdatedAt).reversed(),
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.ASC).build()),
                    Arguments.of(
                            createdByComparator.reversed().thenComparing(Alert::lastUpdatedAt).reversed(),
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.DESC).build()),

                    // LAST_UPDATED_BY field sorting
                    Arguments.of(
                            lastUpdatedByComparator.thenComparing(Alert::lastUpdatedAt).reversed(),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.ASC)
                                    .build()),
                    Arguments.of(
                            lastUpdatedByComparator.reversed().thenComparing(Alert::lastUpdatedAt).reversed(),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.DESC)
                                    .build()),

                    // WEBHOOK_URL field sorting
                    Arguments.of(
                            webhookUrlComparator,
                            SortingField.builder().field(SortableFields.WEBHOOK_URL).direction(Direction.ASC).build()),
                    Arguments.of(
                            webhookUrlComparator.reversed(),
                            SortingField.builder().field(SortableFields.WEBHOOK_URL).direction(Direction.DESC)
                                    .build()));
        }

        @ParameterizedTest
        @MethodSource("getValidFilters")
        @DisplayName("when filter alerts by valid fields, then return filtered alerts")
        void findAlerts__whenFilterAlertsByValidFields__thenReturnFilteredAlerts(
                Function<List<Alert>, AlertFilter> getFilter,
                Function<List<Alert>, List<Alert>> getExpectedAlerts) {
            var mock = prepareMockWorkspace();

            var alerts = IntStream.range(0, 5)
                    .mapToObj(i -> generateAlert())
                    .map(alert -> {
                        var id = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                                HttpStatus.SC_CREATED);
                        return alertResourceClient.getAlertById(id, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
                    })
                    .toList();

            List<Alert> expectedAlerts = getExpectedAlerts.apply(alerts);
            AlertFilter filter = getFilter.apply(alerts);

            findAlertsAndAssertPage(expectedAlerts.reversed(), mock.getLeft(), mock.getRight(), expectedAlerts.size(),
                    1, null, List.of(filter), false);
        }

        private Stream<Arguments> getValidFilters() {
            return Stream.of(
                    // ID field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.ID)
                                    .operator(Operator.EQUAL)
                                    .value(alerts.getFirst().id().toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.ID)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(alerts.getFirst().id().toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts.subList(1, alerts.size())),

                    // NAME field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.NAME)
                                    .operator(Operator.EQUAL)
                                    .value(alerts.getFirst().name())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.NAME)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(alerts.getFirst().name())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts.subList(1, alerts.size())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.NAME)
                                    .operator(Operator.STARTS_WITH)
                                    .value(alerts.getFirst().name().substring(0, 2))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.NAME)
                                    .operator(Operator.ENDS_WITH)
                                    .value(alerts.getFirst().name().substring(3))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.NAME)
                                    .operator(Operator.CONTAINS)
                                    .value(alerts.getFirst().name().substring(2, 5))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),

                    // WEBHOOK_URL field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.WEBHOOK_URL)
                                    .operator(Operator.EQUAL)
                                    .value(alerts.getFirst().webhook().url())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.WEBHOOK_URL)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(alerts.getFirst().webhook().url())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts.subList(1, alerts.size())),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.WEBHOOK_URL)
                                    .operator(Operator.CONTAINS)
                                    .value(alerts.getFirst().webhook().url().substring(5, 10))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of(alerts.getFirst())),

                    // alertType field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.ALERT_TYPE)
                                    .operator(Operator.EQUAL)
                                    .value(alerts.getFirst().alertType().getValue())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts.stream()
                                    .filter(alert -> alert.alertType()
                                            .equals(alerts.getFirst().alertType()))
                                    .toList()),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.ALERT_TYPE)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(alerts.getFirst().alertType().getValue())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts.stream()
                                    .filter(alert -> !alert.alertType()
                                            .equals(alerts.getFirst().alertType()))
                                    .toList()),

                    // CREATED_BY field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.CREATED_BY)
                                    .operator(Operator.EQUAL)
                                    .value(USER)
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.CREATED_BY)
                                    .operator(Operator.STARTS_WITH)
                                    .value(USER.substring(0, 3))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),

                    // LAST_UPDATED_BY field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.LAST_UPDATED_BY)
                                    .operator(Operator.NOT_EQUAL)
                                    .value("non-existent-user")
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.LAST_UPDATED_BY)
                                    .operator(Operator.CONTAINS)
                                    .value(USER.substring(0, 3))
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),

                    // CREATED_AT field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.CREATED_AT)
                                    .operator(Operator.GREATER_THAN)
                                    .value(Instant.now().minus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.CREATED_AT)
                                    .operator(Operator.LESS_THAN)
                                    .value(Instant.now().plus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.CREATED_AT)
                                    .operator(Operator.GREATER_THAN)
                                    .value(Instant.now().plus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of()),

                    // LAST_UPDATED_AT field filtering
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.LAST_UPDATED_AT)
                                    .operator(Operator.GREATER_THAN_EQUAL)
                                    .value(Instant.now().minus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.LAST_UPDATED_AT)
                                    .operator(Operator.GREATER_THAN_EQUAL)
                                    .value(Instant.now().plus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> List.of()),
                    Arguments.of(
                            (Function<List<Alert>, AlertFilter>) alerts -> AlertFilter.builder()
                                    .field(AlertField.LAST_UPDATED_AT)
                                    .operator(Operator.LESS_THAN_EQUAL)
                                    .value(Instant.now().plus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Alert>, List<Alert>>) alerts -> alerts));
        }
    }

    @Nested
    @DisplayName("Delete Alert Batch:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteAlertBatch {

        @Test
        @DisplayName("Success: should delete multiple alerts")
        void deleteAlertBatch__whenMultipleAlerts__thenDeleteSuccessfully() {
            var mock = prepareMockWorkspace();

            // Create multiple alerts
            var alert1 = generateAlert();
            var alert2 = generateAlert();
            var createdAlertId1 = alertResourceClient.createAlert(alert1, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);
            var createdAlertId2 = alertResourceClient.createAlert(alert2, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Delete both alerts
            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(createdAlertId1, createdAlertId2))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);

            // Verify both alerts are deleted
            alertResourceClient.getAlertById(createdAlertId1, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NOT_FOUND);
            alertResourceClient.getAlertById(createdAlertId2, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("Success: should fail empty list")
        void deleteAlertBatch__whenEmptyList__thenReturnValidationError() {
            var mock = prepareMockWorkspace();

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of())
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_UNPROCESSABLE_ENTITY);
        }

        @Test
        @DisplayName("Success: should handle non-existent alert IDs gracefully")
        void deleteAlertBatch__whenNonExistentIds__thenReturnNoContent() {
            var mock = prepareMockWorkspace();

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(UUID.randomUUID(), UUID.randomUUID()))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }
    }

    @Nested
    @DisplayName("Test Webhook:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TestWebhook {

        private WireMockServer externalWebhookServer;
        private static final String WEBHOOK_PATH = "/webhook";
        private static final String WEBHOOK_RESPONSE_BODY = "Internal Server Error";

        @BeforeAll
        void setUpAll() {
            externalWebhookServer = new WireMockServer(0);
            externalWebhookServer.start();
        }

        @AfterAll
        void tearDownAll() {
            if (externalWebhookServer != null) {
                externalWebhookServer.stop();
            }
        }

        @BeforeEach
        void setUp() {
            externalWebhookServer.resetAll();
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Success: should test webhook successfully when webhook server responds with 2xx")
        void testWebhook__whenWebhookServerRespondsWithSuccess__thenReturnSuccessResult(AlertEventType eventType,
                AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();
            var webhookUrl = "http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH;

            // Setup WireMock to return successful response
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"status\":\"success\"}")));

            // Create alert with webhook
            var alert = generateAlert();
            var webhook = alert.webhook().toBuilder()
                    .url(webhookUrl)
                    .build();
            alert = alert.toBuilder()
                    .webhook(webhook)
                    .alertType(alertType)
                    .triggers(List.of(alert.triggers().getFirst().toBuilder()
                            .eventType(eventType)
                            .build()))
                    .build();

            // When
            var result = alertResourceClient.testWebhook(alert, mock.getLeft(), mock.getRight());
            assertThat(result.status()).isEqualTo(WebhookTestResult.Status.SUCCESS);
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.errorMessage()).isNull();

            assertWebhookTestResultRequest(alert, result.requestBody());

            // Verify HTTP call was made
            externalWebhookServer.verify(postRequestedFor(urlEqualTo(WEBHOOK_PATH))
                    .withHeader(HttpHeader.CONTENT_TYPE.toString(), equalTo(MediaType.APPLICATION_JSON)));
        }

        private static Stream<Arguments> testWebhook__whenWebhookServerRespondsWithSuccess__thenReturnSuccessResult() {
            return Stream.of(AlertEventType.values())
                    .flatMap(eventType -> Stream.of(AlertType.values())
                            .map(alertType -> Arguments.of(eventType, alertType)));
        }

        @Test
        @DisplayName("Success: should test webhook and return failure when webhook server responds with non-2xx")
        void testWebhook__whenWebhookServerRespondsWithError__thenReturnFailureResult() {
            // Given
            var mock = prepareMockWorkspace();
            var webhookUrl = "http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH;

            // Setup WireMock to return error response
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(500)
                            .withBody(WEBHOOK_RESPONSE_BODY)));

            // Create alert with webhook
            var alert = generateAlert();
            var webhook = alert.webhook().toBuilder()
                    .url(webhookUrl)
                    .build();
            alert = alert.toBuilder()
                    .webhook(webhook)
                    .build();

            // When
            var result = alertResourceClient.testWebhook(alert, mock.getLeft(), mock.getRight());
            assertThat(result.status()).isEqualTo(WebhookTestResult.Status.FAILURE);
            assertThat(result.statusCode()).isEqualTo(500);
            // asserted exactly, not just for the absence of the body: anything the destination
            // returns is the destination's to know, and the caller chose the destination
            assertThat(result.errorMessage()).isEqualTo("Webhook failed with status 500");

            assertWebhookTestResultRequest(alert, result.requestBody());

            // Verify HTTP call was made
            externalWebhookServer.verify(postRequestedFor(urlEqualTo(WEBHOOK_PATH))
                    .withHeader(HttpHeader.CONTENT_TYPE.toString(), equalTo(MediaType.APPLICATION_JSON)));
        }

        private static final String LONG_HEADER = "X-Long-Header";
        private static final String SHORT_HEADER = "X-Short-Header";

        private Stream<Arguments> updateAlert__whenHeaderValuesAreReadBackMasked__thenStoredValuesAreSent() {
            var newValue = RandomStringUtils.secure().nextAlphanumeric(24);
            Function<Map<String, String>, Map<String, String>> unchanged = read -> read;
            Function<Map<String, String>, Map<String, String>> oneChanged = read -> Map.of(
                    LONG_HEADER, newValue, SHORT_HEADER, read.get(SHORT_HEADER));
            Function<Map<String, String>, Map<String, String>> added = read -> Map.of(
                    LONG_HEADER, read.get(LONG_HEADER), SHORT_HEADER, read.get(SHORT_HEADER), "X-New", newValue);
            Function<Map<String, String>, Map<String, String>> removed = read -> Map.of(
                    LONG_HEADER, read.get(LONG_HEADER));
            Function<Map<String, String>, Map<String, String>> omitted = read -> null;
            return Stream.of(
                    arguments(named("unchanged", unchanged),
                            (Function<Map<String, String>, Map<String, String>>) stored -> stored),
                    arguments(named("one value changed", oneChanged),
                            (Function<Map<String, String>, Map<String, String>>) stored -> Map.of(
                                    LONG_HEADER, newValue, SHORT_HEADER, stored.get(SHORT_HEADER))),
                    arguments(named("header added", added),
                            (Function<Map<String, String>, Map<String, String>>) stored -> Map.of(
                                    LONG_HEADER, stored.get(LONG_HEADER), SHORT_HEADER, stored.get(SHORT_HEADER),
                                    "X-New", newValue)),
                    arguments(named("header removed", removed),
                            (Function<Map<String, String>, Map<String, String>>) stored -> Map.of(
                                    LONG_HEADER, stored.get(LONG_HEADER))),
                    arguments(named("headers omitted", omitted),
                            (Function<Map<String, String>, Map<String, String>>) stored -> Map.of()));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when an alert read with masked header values is saved and tested, then the listener receives the stored values")
        void updateAlert__whenHeaderValuesAreReadBackMasked__thenStoredValuesAreSent(
                Function<Map<String, String>, Map<String, String>> edit,
                Function<Map<String, String>, Map<String, String>> expected) {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedHeaders = Map.of(
                    LONG_HEADER, RandomStringUtils.secure().nextAlphanumeric(32),
                    SHORT_HEADER, RandomStringUtils.secure().nextAlphanumeric(8));
            var alertId = createAlertWithHeaders(storedHeaders, mock);

            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            assertThat(read.webhook().headers()).isEqualTo(Map.of(
                    LONG_HEADER, maskApiKey(storedHeaders.get(LONG_HEADER)),
                    SHORT_HEADER, "********"));

            alertResourceClient.updateAlert(alertId, withHeaders(read, edit.apply(read.webhook().headers())),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);

            var updated = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            alertResourceClient.testWebhook(updated, mock.getLeft(), mock.getRight());

            var request = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH))).getFirst();
            var expectedHeaders = expected.apply(storedHeaders);
            expectedHeaders.forEach((name, value) -> assertThat(request.getHeader(name)).isEqualTo(value));
            Stream.of(LONG_HEADER, SHORT_HEADER, "X-New")
                    .filter(name -> !expectedHeaders.containsKey(name))
                    .forEach(name -> assertThat(request.containsHeader(name)).isFalse());
        }

        private Stream<Arguments> updateAlert__whenMaskedHeaderValueCannotBeResolved__thenRejected() {
            Function<Alert, Alert> renamed = read -> withHeaders(read, Map.of(
                    LONG_HEADER + "-Renamed", read.webhook().headers().get(LONG_HEADER),
                    SHORT_HEADER, read.webhook().headers().get(SHORT_HEADER)));
            Function<Alert, Alert> urlChanged = read -> {
                var alert = withHeaders(read, read.webhook().headers());
                return alert.toBuilder()
                        .webhook(alert.webhook().toBuilder().url(alert.webhook().url() + "/changed").build())
                        .build();
            };
            return Stream.of(arguments(named("header renamed", renamed)), arguments(named("url changed", urlChanged)));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when a masked header value can't be resolved to a stored one, then update and test are rejected")
        void updateAlert__whenMaskedHeaderValueCannotBeResolved__thenRejected(Function<Alert, Alert> edit) {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedHeaders = Map.of(
                    LONG_HEADER, RandomStringUtils.secure().nextAlphanumeric(32),
                    SHORT_HEADER, RandomStringUtils.secure().nextAlphanumeric(8));
            var alertId = createAlertWithHeaders(storedHeaders, mock);
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            var edited = edit.apply(read);

            alertResourceClient.updateAlert(alertId, edited, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);
            try (var response = alertResourceClient.testWebhookWithResponse(edited, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }

            alertResourceClient.testWebhook(read, mock.getLeft(), mock.getRight());
            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
            assertThat(requests).hasSize(1);
            storedHeaders.forEach((name, value) -> assertThat(requests.getFirst().getHeader(name)).isEqualTo(value));
        }

        private Stream<Arguments> updateAlert__whenSecretTokenIsReadBackMasked__thenStoredTokenIsSent() {
            var newToken = RandomStringUtils.secure().nextAlphanumeric(32);
            UnaryOperator<String> unchanged = read -> read;
            UnaryOperator<String> replaced = read -> newToken;
            UnaryOperator<String> omitted = read -> null;
            return Stream.of(
                    arguments(named("unchanged", unchanged), (UnaryOperator<String>) stored -> stored),
                    arguments(named("new token", replaced), (UnaryOperator<String>) stored -> newToken),
                    // the form clears the token by omitting it, which removes it
                    arguments(named("omitted", omitted), (UnaryOperator<String>) stored -> null));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when an alert read with a masked secret token is saved and tested, then the listener receives the stored token")
        void updateAlert__whenSecretTokenIsReadBackMasked__thenStoredTokenIsSent(UnaryOperator<String> edit,
                UnaryOperator<String> expected) {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedToken = RandomStringUtils.secure().nextAlphanumeric(32);
            var alertId = createAlertWithSecretToken(storedToken, mock);

            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            var readToken = readSecretToken(read);
            assertThat(readToken).isEqualTo(maskApiKey(storedToken));

            alertResourceClient.updateAlert(alertId, withSecretToken(read.toBuilder().name("edited").build(),
                    edit.apply(readToken)), mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);

            var updated = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_OK);
            assertThat(updated.name()).isEqualTo("edited");
            alertResourceClient.testWebhook(withSecretToken(updated, readSecretToken(updated)), mock.getLeft(),
                    mock.getRight());

            var request = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH))).getFirst();
            var expectedToken = expected.apply(storedToken);
            if (expectedToken == null) {
                assertThat(request.containsHeader(HttpHeaders.AUTHORIZATION)).isFalse();
            } else {
                assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(BEARER_PREFIX + expectedToken);
            }
        }

        @Test
        @DisplayName("when a masked secret token is sent with another url, then update and test are rejected")
        void updateAlert__whenMaskedSecretTokenIsSentWithAnotherUrl__thenRejected() {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedToken = RandomStringUtils.secure().nextAlphanumeric(32);
            var alertId = createAlertWithSecretToken(storedToken, mock);
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            var masked = withSecretToken(read, readSecretToken(read));
            var edited = masked.toBuilder()
                    .webhook(masked.webhook().toBuilder().url(masked.webhook().url() + "/changed").build())
                    .build();

            alertResourceClient.updateAlert(alertId, edited, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);
            try (var response = alertResourceClient.testWebhookWithResponse(edited, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }

            alertResourceClient.testWebhook(masked, mock.getLeft(), mock.getRight());
            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
            assertThat(requests).hasSize(1);
            assertThat(requests.getFirst().getHeader(HttpHeaders.AUTHORIZATION))
                    .isEqualTo(BEARER_PREFIX + storedToken);
        }

        @Test
        void saveOrTestAlert__whenHostHeaderIsSet__thenRejected() {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedToken = RandomStringUtils.secure().nextAlphanumeric(32);
            var alertId = createAlertWithSecretToken(storedToken, mock);
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            var withHost = withSecretToken(
                    withHeaders(read, Map.of("host", RandomStringUtils.secure().nextAlphabetic(10) + ".example")),
                    readSecretToken(read));
            var expectedError = new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                    "header 'host' can't be set, the URL sets it");

            try (var response = alertResourceClient.createAlertWithResponse(withHost.toBuilder().id(null)
                    .name(RandomStringUtils.secure().nextAlphanumeric(20)).build(),
                    mock.getLeft(), mock.getRight())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(expectedError);
            }
            alertResourceClient.updateAlert(alertId, withHost, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);
            try (var response = alertResourceClient.testWebhookWithResponse(withHost, mock.getLeft(),
                    mock.getRight())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(expectedError);
            }

            assertThat(externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)))).isEmpty();
        }

        @Test
        void updateAlert__whenTheStoredSecretTokenIsItselfAMask__thenItHasToBeEnteredAgain() throws SQLException {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedMask = maskApiKey(RandomStringUtils.secure().nextAlphanumeric(32));
            var alertId = createAlertWithSecretToken(RandomStringUtils.secure().nextAlphanumeric(32), mock);
            try (var connection = MYSQL.createConnection("");
                    var statement = connection.prepareStatement(
                            "UPDATE webhooks SET secret_token = ? WHERE id = (SELECT webhook_id FROM alerts WHERE id = ?)")) {
                statement.setString(1, EncryptionUtils.encrypt(storedMask));
                statement.setString(2, alertId.toString());
                assertThat(statement.executeUpdate()).isEqualTo(1);
            }
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            assertThat(readSecretToken(read)).isEqualTo(storedMask);

            alertResourceClient.updateAlert(alertId, withSecretToken(read, storedMask), mock.getLeft(),
                    mock.getRight(), HttpStatus.SC_BAD_REQUEST);

            var newToken = RandomStringUtils.secure().nextAlphanumeric(32);
            alertResourceClient.updateAlert(alertId, withSecretToken(read, newToken), mock.getLeft(),
                    mock.getRight(), HttpStatus.SC_NO_CONTENT);
            alertResourceClient.testWebhook(withSecretToken(read, maskApiKey(newToken)), mock.getLeft(),
                    mock.getRight());
            var request = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH))).getFirst();
            assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(BEARER_PREFIX + newToken);
        }

        private Stream<Arguments> updateAlert__whenMaskedValueDoesNotMatchTheStoredOne__thenRejected() {
            var otherValue = RandomStringUtils.secure().nextAlphanumeric(32);
            UnaryOperator<Alert> tokenOfAnotherValue = read -> withSecretToken(read, maskApiKey(otherValue));
            UnaryOperator<Alert> headerWithNothingStored = read -> withSecretToken(
                    withHeaders(read, Map.of("X-Long-Header", maskApiKey(otherValue))), readSecretToken(read));
            UnaryOperator<Alert> tokenOnlyOfAsterisks = read -> withSecretToken(read, "*".repeat(8));
            return Stream.of(
                    arguments(named("token masked from another value", tokenOfAnotherValue)),
                    arguments(named("header masked with nothing stored", headerWithNothingStored)),
                    arguments(named("token of asterisks only", tokenOnlyOfAsterisks)));
        }

        @ParameterizedTest
        @MethodSource
        void updateAlert__whenMaskedValueDoesNotMatchTheStoredOne__thenRejected(UnaryOperator<Alert> edit) {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var storedToken = RandomStringUtils.secure().nextAlphanumeric(32);
            var alertId = createAlertWithSecretToken(storedToken, mock);
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);

            alertResourceClient.updateAlert(alertId, edit.apply(read), mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_BAD_REQUEST);

            alertResourceClient.testWebhook(withSecretToken(read, readSecretToken(read)), mock.getLeft(),
                    mock.getRight());
            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
            assertThat(requests).hasSize(1);
            assertThat(requests.getFirst().getHeader(HttpHeaders.AUTHORIZATION))
                    .isEqualTo(BEARER_PREFIX + storedToken);
            assertThat(requests.getFirst().containsHeader("X-Long-Header")).isFalse();
        }

        @Test
        void testWebhook__whenTheAlertNoLongerExists__thenMaskedValuesAreRejected() {
            var mock = prepareMockWorkspace();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH)).willReturn(aResponse().withStatus(200)));
            var alertId = createAlertWithSecretToken(RandomStringUtils.secure().nextAlphanumeric(32), mock);
            var read = alertResourceClient.getAlertById(alertId, mock.getLeft(), mock.getRight(), HttpStatus.SC_OK);
            alertResourceClient.deleteAlertBatch(BatchDelete.builder().ids(Set.of(alertId)).build(), mock.getLeft(),
                    mock.getRight(), HttpStatus.SC_NO_CONTENT);

            try (var response = alertResourceClient.testWebhookWithResponse(withSecretToken(read,
                    readSecretToken(read)), mock.getLeft(), mock.getRight())) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
            }
            assertThat(externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)))).isEmpty();
        }

        private UUID createAlertWithSecretToken(String secretToken, Pair<String, String> mock) {
            var alert = generateAlert();
            return alertResourceClient.createAlert(alert.toBuilder()
                    .alertType(AlertType.GENERAL)
                    .webhook(alert.webhook().toBuilder()
                            .url("http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH)
                            .secretToken(secretToken)
                            .headers(null)
                            .build())
                    .build(), mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);
        }

        // Reading the response encrypts the token it got, as the server does; this is what a client saw.
        private String readSecretToken(Alert read) {
            var secretToken = read.webhook().secretToken();
            return secretToken == null ? null : EncryptionUtils.decrypt(secretToken);
        }

        private Alert withSecretToken(Alert alert, String secretToken) {
            return alert.toBuilder()
                    .webhook(alert.webhook().toBuilder().secretToken(secretToken).build())
                    .build();
        }

        private UUID createAlertWithHeaders(Map<String, String> headers, Pair<String, String> mock) {
            var alert = generateAlert();
            return alertResourceClient.createAlert(alert.toBuilder()
                    .alertType(AlertType.GENERAL)
                    .webhook(alert.webhook().toBuilder()
                            .url("http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH)
                            .headers(headers)
                            .build())
                    .build(), mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);
        }

        private Alert withHeaders(Alert read, Map<String, String> headers) {
            return read.toBuilder()
                    .webhook(read.webhook().toBuilder().secretToken(null).headers(headers).build())
                    .build();
        }

        private void assertWebhookTestResultRequest(Alert alert, String requestBodyJson) {
            try {
                // Deserialize the JSON string based on alert type
                if (alert.alertType() == AlertType.GENERAL) {
                    // For GENERAL alerts, verify the full webhook event structure
                    WebhookEvent<Map<String, Object>> actualEvent = (WebhookEvent<Map<String, Object>>) JsonUtils
                            .readValue(requestBodyJson, WebhookEvent.class);

                    // Verify the webhook event is not null
                    assertThat(actualEvent).isNotNull();

                    // Verify event metadata
                    assertThat(actualEvent.getId()).isNotNull();
                    assertThat(actualEvent.getAlertId()).isEqualTo(alert.id());
                    assertThat(actualEvent.getCreatedAt()).isNotNull();
                    assertThat(actualEvent.getMaxRetries()).isEqualTo(1);

                    assertThat(actualEvent.getEventType()).isEqualTo(alert.triggers().getFirst().eventType());

                    // Verify payload
                    Map<String, Object> payload = actualEvent.getPayload();

                    // Verify payload fields
                    assertThat(payload.get("alertId")).isEqualTo(alert.id().toString());
                    assertThat(payload.get("alertName")).isEqualTo(alert.name());
                    assertThat(payload.get("eventType")).isEqualTo(alert.triggers().getFirst().eventType().getValue());
                    assertThat(payload.get("aggregationType")).isEqualTo("consolidated");

                    // Verify eventIds
                    @SuppressWarnings("unchecked")
                    var eventIds = (Collection<String>) payload.get("eventIds");
                    assertThat(eventIds).hasSize(1);

                    // Verify eventCount
                    assertThat(payload.get("eventCount")).isEqualTo(1);

                    // Verify userNames
                    @SuppressWarnings("unchecked")
                    var userNames = (Collection<String>) payload.get("userNames");
                    assertThat(userNames).isNotNull();
                    assertThat(userNames).hasSize(1);
                    assertThat(userNames).contains("test-user");

                    // Verify metadata
                    var metadata = (Collection<?>) payload.get("metadata");
                    assertThat(metadata).isNotNull();
                    assertThat(metadata).hasSize(1);

                    // Verify message format
                    assertThat(payload.get("message").toString())
                            .isEqualTo(String.format("Alert '%s': %d %s events aggregated",
                                    alert.name(), eventIds.size(), alert.triggers().getFirst().eventType().getValue()));
                } else if (alert.alertType() == AlertType.SLACK) {
                    // For SLACK just verify it's valid JSON
                    var slackPayload = JsonUtils.readValue(requestBodyJson, SlackWebhookPayload.class);
                    assertThat(slackPayload).isNotNull();
                } else if (alert.alertType() == AlertType.PAGERDUTY) {
                    // For PAGERDUTY just verify it's valid JSON
                    var pagerDutyPayload = JsonUtils.readValue(requestBodyJson, PagerDutyWebhookPayload.class);
                    assertThat(pagerDutyPayload).isNotNull();
                }

            } catch (Exception e) {
                throw new RuntimeException("Failed to deserialize webhook request body", e);
            }
        }
    }

    @Nested
    @DisplayName("Test Alert Events:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TestAlertEvents {

        private WireMockServer externalWebhookServer;
        private static final String WEBHOOK_PATH = "/webhook";
        private String webhookUrl;

        @BeforeAll
        void setUpAll() {
            externalWebhookServer = new WireMockServer(0);
            externalWebhookServer.start();
        }

        @AfterAll
        void tearDownAll() {
            if (externalWebhookServer != null) {
                externalWebhookServer.stop();
            }
        }

        @BeforeEach
        void setUp() {
            externalWebhookServer.resetAll();

            // Setup WireMock to return successful response
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"status\":\"success\"}")));

            webhookUrl = "http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH;
        }

        private Alert createAlertForEvent(AlertTrigger alertTrigger) {
            var alert = generateAlert();
            var webhook = alert.webhook().toBuilder()
                    .url(webhookUrl)
                    .build();
            return alert.toBuilder()
                    .webhook(webhook)
                    .alertType(AlertType.GENERAL)
                    .triggers(List.of(alertTrigger))
                    .enabled(true)
                    .build();
        }

        @Test
        @DisplayName("Success: should successfully send prompt creation event to webhook")
        void testCreatePromptEvent__whenWebhookServerReceivesAlert() {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_CREATED)
                    .build());

            // First create an alert for the event
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a prompt to trigger the event
            var expectedPrompt = buildPrompt()
                    .toBuilder()
                    .versionCount(0L)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            promptResourceClient.createPrompt(expectedPrompt, mock.getLeft(), mock.getRight());
            var defaultProjectId = projectResourceClient.getByName(DEFAULT_PROJECT, mock.getLeft(), mock.getRight())
                    .id();

            var payload = verifyWebhookCalledAndGetPayload(alert);
            Prompt prompt = JsonUtils.readValue(payload, Prompt.class);

            assertThat(prompt)
                    .usingRecursiveComparison(
                            RecursiveComparisonConfiguration.builder()
                                    .withIgnoredFields(PROMPT_TRIGGER_PAYLOAD_IGNORED_FIELDS)
                                    .withComparatorForType(
                                            PromptResourceTest::comparatorForCreateAtAndUpdatedAt,
                                            Instant.class)
                                    .build())
                    .isEqualTo(expectedPrompt.toBuilder().projectId(defaultProjectId).build());
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Success: should successfully send prompt deletion event to webhook")
        void testDeletePromptEvent__whenWebhookServerReceivesAlert(TriConsumer<UUID, String, String> deleteAction) {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_DELETED)
                    .build());

            // First create an alert for the event
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a prompt to trigger the event
            var prompt = buildPrompt()
                    .toBuilder()
                    .versionCount(0L)
                    .projectId(null)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            var promptId = promptResourceClient.createPrompt(prompt, mock.getLeft(), mock.getRight());
            var actualPrompt = promptResourceClient.getPrompt(promptId, mock.getLeft(), mock.getRight());

            // Now delete the prompt to trigger the deletion event
            deleteAction.accept(promptId, mock.getRight(), mock.getLeft());

            var payload = verifyWebhookCalledAndGetPayload(alert);
            List<Prompt> prompts = JsonUtils.readCollectionValue(payload, List.class, Prompt.class);

            assertThat(prompts).hasSize(1);
            assertThat(prompts.getFirst())
                    .usingRecursiveComparison(
                            RecursiveComparisonConfiguration.builder()
                                    .withIgnoredFields(PROMPT_TRIGGER_PAYLOAD_IGNORED_FIELDS)
                                    .withComparatorForType(
                                            PromptResourceTest::comparatorForCreateAtAndUpdatedAt,
                                            Instant.class)
                                    .build())
                    .isEqualTo(actualPrompt);
        }

        Stream<Arguments> testDeletePromptEvent__whenWebhookServerReceivesAlert() {
            return Stream.of(
                    Arguments.of(
                            (TriConsumer<UUID, String, String>) (promptId, workspace, apiKey) -> promptResourceClient
                                    .deletePrompt(promptId, apiKey, workspace)),
                    Arguments.of(
                            (TriConsumer<UUID, String, String>) (promptId, workspace, apiKey) -> promptResourceClient
                                    .deletePromptBatch(Set.of(promptId), apiKey, workspace)));
        }

        @Test
        @DisplayName("Success: should send each deleted prompt with its own latest version to webhook")
        void deletePromptsEvent__whenPromptsHaveSeveralVersions__thenPayloadHasEachLatestVersion() {
            // Given
            var mock = prepareMockWorkspace();

            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_DELETED)
                    .build());

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            var expectedPrompts = IntStream.range(0, 3)
                    .mapToObj(i -> {
                        var prompt = buildPrompt();
                        var promptId = promptResourceClient.createPrompt(prompt, mock.getLeft(), mock.getRight());
                        var lastVersion = IntStream.range(0, 3)
                                .mapToObj(j -> promptResourceClient.createPromptVersion(prompt, mock.getLeft(),
                                        mock.getRight()))
                                .toList()
                                .getLast();
                        var actualPrompt = promptResourceClient.getPrompt(promptId, mock.getLeft(), mock.getRight());
                        // The latest version is the last one created, not the one a read returns
                        return actualPrompt.toBuilder()
                                .latestVersion(lastVersion)
                                .build();
                    })
                    .toList();

            // When
            promptResourceClient.deletePromptBatch(expectedPrompts.stream().map(Prompt::id).collect(Collectors.toSet()),
                    mock.getLeft(), mock.getRight());

            // Then
            var payload = verifyWebhookCalledAndGetPayload(alert);
            List<Prompt> prompts = JsonUtils.readCollectionValue(payload, List.class, Prompt.class);

            assertThat(prompts)
                    .usingRecursiveFieldByFieldElementComparator(
                            RecursiveComparisonConfiguration.builder()
                                    // The read API's view hides the prompt type, and the payload's version JSON
                                    // leaves out the template structure the create response carries
                                    .withIgnoredFields("type", "latestVersion.templateStructure")
                                    .withComparatorForType(
                                            PromptResourceTest::comparatorForCreateAtAndUpdatedAt,
                                            Instant.class)
                                    .build())
                    .containsExactlyInAnyOrderElementsOf(expectedPrompts);
        }

        @Test
        @DisplayName("Success: should successfully send prompt commit event to webhook")
        void testPromptCommitEvent__whenWebhookServerReceivesAlert() {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_COMMITTED)
                    .build());

            // First create an alert for the event
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a prompt and commit to trigger the event
            var expectedPrompt = buildPrompt();
            var expectedPromptVersion = promptResourceClient.createPromptVersion(expectedPrompt, mock.getLeft(),
                    mock.getRight());

            var payload = verifyWebhookCalledAndGetPayload(alert);
            PromptVersion promptVersion = JsonUtils.readValue(payload, PromptVersion.class);

            assertThat(promptVersion)
                    .usingRecursiveComparison(
                            RecursiveComparisonConfiguration.builder()
                                    .withComparatorForType(
                                            PromptResourceTest::comparatorForCreateAtAndUpdatedAt,
                                            Instant.class)
                                    .build())
                    .isEqualTo(expectedPromptVersion);
        }

        @ParameterizedTest
        @MethodSource("feedbackScoreThresholdProvider")
        @DisplayName("when trace feedback score exceeds threshold, then feedback score alert webhook is called")
        void whenSingleTraceFeedbackScoreIsCreated_thenWebhookIsCalledBasedOnProjectScope(boolean isProjectScoped,
                MetricsAlertJob.Operator operator, BigDecimal feedbackScoreValue, BigDecimal threshold,
                boolean shouldTrigger) {
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create a trace
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create a feedback score
            String feedbackScoreName = "accuracy";
            FeedbackScore feedbackScore = factory.manufacturePojo(FeedbackScore.class).toBuilder()
                    .name(feedbackScoreName)
                    .value(feedbackScoreValue)
                    .source(ScoreSource.SDK)
                    .build();
            traceResourceClient.feedbackScore(trace.id(), feedbackScore, mock.getRight(), mock.getLeft());

            // Create an alert with feedback score threshold configuration
            var alertTrigger = triggerWithFeedbackScoreThreshold(AlertEventType.TRACE_FEEDBACK_SCORE,
                    isProjectScoped ? projectId : null, feedbackScoreName, threshold.toPlainString(), "60", operator);

            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            if (shouldTrigger) {
                // Wait for MetricsAlertJob to run and verify webhook was called
                var payload = verifyWebhookCalledAndGetPayload(alert);

                // Verify payload contains feedback score metrics information
                MetricsAlertPayload feedbackScorePayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

                verifyMetricsPayload(feedbackScorePayload, "TRACE_FEEDBACK_SCORE",
                        formatDecimal(feedbackScoreValue), formatDecimal(threshold), "60",
                        isProjectScoped ? projectId : null, isProjectScoped ? projectName : null);
            } else {
                // Verify webhook was NOT called (alert not triggered)
                Awaitility.await()
                        .pollDelay(java.time.Duration.ofSeconds(2))
                        .atMost(java.time.Duration.ofSeconds(3))
                        .untilAsserted(() -> {
                            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                            assertThat(requests).isEmpty();
                        });
            }

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("feedbackScoreThresholdProvider")
        @DisplayName("when thread feedback score exceeds threshold, then thread feedback score alert webhook is called")
        void whenSingleTraceThreadFeedbackScoreIsCreated_thenWebhookIsCalledBasedOnProjectScope(
                boolean isProjectScoped, MetricsAlertJob.Operator operator, BigDecimal feedbackScoreValue,
                BigDecimal threshold, boolean shouldTrigger) {
            var mock = prepareMockWorkspace();

            // Create a project
            var project = factory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, mock.getLeft(), mock.getRight());

            // Create a thread with multiple traces
            var threadId = UUID.randomUUID().toString();
            var traces = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .threadId(threadId)
                            .projectName(project.name())
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, mock.getLeft(), mock.getRight());

            // Wait for the thread to be created
            Awaitility.await().untilAsserted(() -> {
                var thread = traceResourceClient.getTraceThread(threadId, projectId, mock.getLeft(), mock.getRight());
                assertThat(thread.threadModelId()).isNotNull();
            });

            // Get the thread
            var thread = traceResourceClient.getTraceThread(threadId, projectId, mock.getLeft(), mock.getRight());

            // Close thread
            traceResourceClient.closeTraceThread(thread.id(), projectId, project.name(), mock.getLeft(),
                    mock.getRight());

            // Create a feedback score for the thread
            String feedbackScoreName = "helpfulness";
            var feedbackScoreBatchItem = FeedbackScoreBatchItemThread.builder()
                    .threadId(thread.id())
                    .projectName(project.name())
                    .name(feedbackScoreName)
                    .value(feedbackScoreValue)
                    .source(ScoreSource.SDK)
                    .build();

            traceResourceClient.threadFeedbackScores(List.of(feedbackScoreBatchItem), mock.getLeft(), mock.getRight());

            // Create an alert with thread feedback score threshold configuration
            var alertTrigger = triggerWithFeedbackScoreThreshold(AlertEventType.TRACE_THREAD_FEEDBACK_SCORE,
                    isProjectScoped ? projectId : null, feedbackScoreName, threshold.toPlainString(), "60", operator);

            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            if (shouldTrigger) {
                // Wait for MetricsAlertJob to run and verify webhook was called
                var payload = verifyWebhookCalledAndGetPayload(alert);

                // Verify payload contains feedback score metrics information
                MetricsAlertPayload feedbackScorePayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

                verifyMetricsPayload(feedbackScorePayload, "TRACE_THREAD_FEEDBACK_SCORE",
                        formatDecimal(feedbackScoreValue), formatDecimal(threshold), "60",
                        isProjectScoped ? projectId : null, isProjectScoped ? project.name() : null);
            } else {
                // Verify webhook was NOT called (alert not triggered)
                Awaitility.await()
                        .pollDelay(java.time.Duration.ofSeconds(2))
                        .atMost(java.time.Duration.ofSeconds(3))
                        .untilAsserted(() -> {
                            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                            assertThat(requests).isEmpty();
                        });
            }

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("AND group: webhook fires only when all conditions in the group cross their thresholds")
        void whenFeedbackScoreAndGroupCrosses__thenSingleWebhookFires(boolean allCross) {
            var mock = prepareMockWorkspace();

            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Two feedback scores on the same trace. When allCross is true, both predicates fire;
            // when false, the second predicate fails, so the AND group must not fire.
            BigDecimal hallucinationValue = BigDecimal.valueOf(0.9);
            BigDecimal relevanceValue = allCross ? BigDecimal.valueOf(0.3) : BigDecimal.valueOf(0.8);
            traceResourceClient.feedbackScore(trace.id(),
                    factory.manufacturePojo(FeedbackScore.class).toBuilder()
                            .name("hallucination").value(hallucinationValue).source(ScoreSource.SDK).build(),
                    mock.getRight(), mock.getLeft());
            traceResourceClient.feedbackScore(trace.id(),
                    factory.manufacturePojo(FeedbackScore.class).toBuilder()
                            .name("answer_relevance").value(relevanceValue).source(ScoreSource.SDK).build(),
                    mock.getRight(), mock.getLeft());

            var trigger = feedbackScoreTriggerWithGroups(
                    AlertEventType.TRACE_FEEDBACK_SCORE, projectId,
                    List.of(
                            new GroupedScoreSpec(0, "hallucination", "0.7", "60",
                                    MetricsAlertJob.Operator.GREATER_THAN),
                            new GroupedScoreSpec(0, "answer_relevance", "0.5", "60",
                                    MetricsAlertJob.Operator.LESS_THAN)));
            var alert = createAlertForEvent(trigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            if (allCross) {
                var payload = verifyWebhookCalledAndGetPayload(alert);
                MetricsAlertPayload metricsPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);
                assertThat(metricsPayload.groupIndex()).isEqualTo(0);
                assertThat(metricsPayload.conditions()).hasSize(2);
                assertThat(metricsPayload.conditions())
                        .extracting(MetricsAlertPayload.Condition::feedbackScoreName)
                        .containsExactlyInAnyOrder("hallucination", "answer_relevance");
            } else {
                Awaitility.await()
                        .pollDelay(java.time.Duration.ofSeconds(2))
                        .atMost(java.time.Duration.ofSeconds(3))
                        .untilAsserted(() -> {
                            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                            assertThat(requests).isEmpty();
                        });
            }

            alertResourceClient.deleteAlertBatch(BatchDelete.builder().ids(Set.of(alertId)).build(),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);
        }

        @Test
        @DisplayName("OR across groups: each crossing group fires its own consolidated webhook")
        void whenFeedbackScoreOrGroups__thenIndependentWebhooks() {
            var mock = prepareMockWorkspace();

            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Both scores cross their respective thresholds, but they belong to different OR-groups,
            // so each group must produce its own webhook (two total).
            traceResourceClient.feedbackScore(trace.id(),
                    factory.manufacturePojo(FeedbackScore.class).toBuilder()
                            .name("hallucination").value(BigDecimal.valueOf(0.9)).source(ScoreSource.SDK).build(),
                    mock.getRight(), mock.getLeft());
            traceResourceClient.feedbackScore(trace.id(),
                    factory.manufacturePojo(FeedbackScore.class).toBuilder()
                            .name("faithfulness").value(BigDecimal.valueOf(0.95)).source(ScoreSource.SDK).build(),
                    mock.getRight(), mock.getLeft());

            var trigger = feedbackScoreTriggerWithGroups(
                    AlertEventType.TRACE_FEEDBACK_SCORE, projectId,
                    List.of(
                            new GroupedScoreSpec(0, "hallucination", "0.7", "60",
                                    MetricsAlertJob.Operator.GREATER_THAN),
                            new GroupedScoreSpec(1, "faithfulness", "0.8", "60",
                                    MetricsAlertJob.Operator.GREATER_THAN)));
            var alert = createAlertForEvent(trigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            Awaitility.await().untilAsserted(() -> {
                var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                assertThat(requests).hasSize(2);
            });

            var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
            Set<Integer> firedGroupIndices = requests.stream()
                    .map(req -> {
                        WebhookEvent<Map<String, Object>> event = JsonUtils.readValue(req.getBodyAsString(),
                                WebhookEvent.class);
                        @SuppressWarnings("unchecked")
                        List<Object> metadata = (List<Object>) event.getPayload().get("metadata");
                        String payloadJson = JsonUtils.writeValueAsString(metadata.getFirst());
                        return JsonUtils.readValue(payloadJson, MetricsAlertPayload.class).groupIndex();
                    })
                    .collect(Collectors.toSet());
            assertThat(firedGroupIndices).containsExactlyInAnyOrder(0, 1);

            alertResourceClient.deleteAlertBatch(BatchDelete.builder().ids(Set.of(alertId)).build(),
                    mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);
        }

        static Stream<Arguments> feedbackScoreThresholdProvider() {
            return Stream.of(
                    // GREATER_THAN operator - should trigger when score > threshold
                    Arguments.of(true, MetricsAlertJob.Operator.GREATER_THAN, BigDecimal.valueOf(0.8),
                            BigDecimal.valueOf(0.5), true),
                    Arguments.of(false, MetricsAlertJob.Operator.GREATER_THAN, BigDecimal.valueOf(0.8),
                            BigDecimal.valueOf(0.5), true),
                    Arguments.of(true, MetricsAlertJob.Operator.GREATER_THAN, BigDecimal.valueOf(0.3),
                            BigDecimal.valueOf(0.5), false),

                    // LESS_THAN operator - should trigger when score < threshold
                    Arguments.of(true, MetricsAlertJob.Operator.LESS_THAN, BigDecimal.valueOf(0.3),
                            BigDecimal.valueOf(0.5), true),
                    Arguments.of(false, MetricsAlertJob.Operator.LESS_THAN, BigDecimal.valueOf(0.3),
                            BigDecimal.valueOf(0.5), true),
                    Arguments.of(true, MetricsAlertJob.Operator.LESS_THAN, BigDecimal.valueOf(0.8),
                            BigDecimal.valueOf(0.5), false));
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("when trace errors exceed threshold, then error alert webhook is called")
        void whenTraceErrorsExceedThreshold_thenErrorAlertWebhookIsCalled(boolean isProjectScoped) {
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create an alert with error threshold configuration
            // Threshold: 2 errors, Window: 60 seconds
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_ERRORS,
                    AlertTriggerConfigType.THRESHOLD_ERRORS,
                    isProjectScoped ? projectId : null, "2", "60");

            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create traces with errors that exceed the threshold (3 > 2)
            List<Trace> tracesWithErrors = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName)
                            .usage(null)
                            .visibilityMode(null)
                            .build())
                    .toList();

            traceResourceClient.batchCreateTraces(tracesWithErrors, mock.getLeft(), mock.getRight());

            // Wait for MetricsAlertJob to run and verify webhook was called
            var payload = verifyWebhookCalledAndGetPayload(alert);

            // Verify payload contains error metrics information
            MetricsAlertPayload errorPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

            verifyMetricsPayload(errorPayload, "TRACE_ERRORS", "3", "2", "60", isProjectScoped ? projectId : null,
                    isProjectScoped ? projectName : null);

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("traceGuardrailsTriggeredProjectScopeProvider")
        @DisplayName("when guardrails are triggered for a trace, then webhook is called based on project scope")
        void whenGuardrailsAreTriggeredForTrace_thenWebhookIsCalledBasedOnProjectScope(
                Function<UUID, AlertTrigger> getAlertTrigger) {
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create an alert with or without project scope configuration
            var alert = createAlertForEvent(getAlertTrigger.apply(projectId));
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a trace
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create guardrails for the trace
            Guardrail guardrail = factory.manufacturePojo(Guardrail.class).toBuilder()
                    .entityId(trace.id())
                    .secondaryId(idGenerator.generateId())
                    .projectName(projectName)
                    .result(GuardrailResult.FAILED)
                    .build();
            guardrailsResourceClient.addBatch(List.of(guardrail), mock.getLeft(), mock.getRight());

            // Wait for webhook call and verify
            var payload = verifyWebhookCalledAndGetPayload(alert);
            List<Guardrail> guardrails = JsonUtils.readCollectionValue(payload, List.class, Guardrail.class);

            assertThat(guardrails).hasSize(1);
            Guardrail actualGuardrail = guardrails.getFirst();

            // Assert guardrail details using recursive comparison
            assertThat(actualGuardrail)
                    .usingRecursiveComparison(
                            RecursiveComparisonConfiguration.builder()
                                    .withIgnoredFields("id", "projectId")
                                    .build())
                    .isEqualTo(guardrail);
        }

        @Test
        @DisplayName("when a guardrail-type filter is configured, webhook fires only for matching guardrail types")
        void whenGuardrailTypeFilterConfigured__thenWebhookFiresOnlyForMatchingType() {
            var mock = prepareMockWorkspace();

            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Alert fires only for PII guardrails
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                    .triggerConfigs(List.of(AlertTriggerConfig.builder()
                            .type(AlertTriggerConfigType.FILTER_GUARDRAIL_TYPE)
                            .configValue(Map.of(
                                    AlertTriggerConfig.GUARDRAIL_TYPES_CONFIG_KEY, GuardrailType.PII.name()))
                            .build()))
                    .build()).toBuilder()
                    .projectId(projectId)
                    .build();
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // A TOPIC guardrail fails — webhook should NOT fire
            Trace topicTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName).usage(null).visibilityMode(null).build();
            traceResourceClient.createTrace(topicTrace, mock.getLeft(), mock.getRight());
            Guardrail topicGuardrail = factory.manufacturePojo(Guardrail.class).toBuilder()
                    .entityId(topicTrace.id()).secondaryId(idGenerator.generateId())
                    .projectName(projectName).name(GuardrailType.TOPIC).result(GuardrailResult.FAILED).build();
            guardrailsResourceClient.addBatch(List.of(topicGuardrail), mock.getLeft(), mock.getRight());

            Awaitility.await()
                    .pollDelay(java.time.Duration.ofSeconds(2))
                    .atMost(java.time.Duration.ofSeconds(3))
                    .untilAsserted(() -> {
                        var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                        assertThat(requests).isEmpty();
                    });

            // A PII guardrail fails — webhook SHOULD fire
            Trace piiTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName).usage(null).visibilityMode(null).build();
            traceResourceClient.createTrace(piiTrace, mock.getLeft(), mock.getRight());
            Guardrail piiGuardrail = factory.manufacturePojo(Guardrail.class).toBuilder()
                    .entityId(piiTrace.id()).secondaryId(idGenerator.generateId())
                    .projectName(projectName).name(GuardrailType.PII).result(GuardrailResult.FAILED).build();
            guardrailsResourceClient.addBatch(List.of(piiGuardrail), mock.getLeft(), mock.getRight());

            var payload = verifyWebhookCalledAndGetPayload(alert);
            List<Guardrail> guardrails = JsonUtils.readCollectionValue(payload, List.class, Guardrail.class);
            assertThat(guardrails).hasSize(1);
            assertThat(guardrails.getFirst().name()).isEqualTo(GuardrailType.PII);
        }

        @Test
        @DisplayName("Success: should successfully send experiment finished event to webhook")
        void testExperimentFinishedEvent__whenWebhookServerReceivesAlert() {
            // Given
            var mock = prepareMockWorkspace();

            // Create a dataset
            var dataset = buildDataset();
            UUID datasetId = datasetResourceClient.createDataset(dataset, mock.getLeft(), mock.getRight());

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.EXPERIMENT_FINISHED)
                    .build());

            // First create an alert for the event
            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create experiments
            List<Experiment> expectedExperiments = IntStream.range(0, 3)
                    .mapToObj(i -> experimentResourceClient.createPartialExperiment()
                            .datasetName(dataset.name())
                            .build())
                    .toList();

            Set<UUID> experimentIds = expectedExperiments.stream()
                    .map(experiment -> experimentResourceClient.create(experiment, mock.getLeft(), mock.getRight()))
                    .collect(Collectors.toSet());

            // Finish experiments to trigger the event
            experimentResourceClient.finishExperiments(experimentIds, mock.getLeft(), mock.getRight());

            // Wait for webhook call and verify
            var payload = verifyWebhookCalledAndGetPayload(alert);
            List<Experiment> actualExperiments = JsonUtils.readCollectionValue(payload, List.class, Experiment.class);

            assertThat(actualExperiments).hasSize(3);

            // Verify that all experiment IDs match
            Set<UUID> actualExperimentIds = actualExperiments.stream()
                    .map(Experiment::id)
                    .collect(Collectors.toSet());
            assertThat(actualExperimentIds).containsExactlyInAnyOrderElementsOf(experimentIds);

            // Verify dataset ID is correct for all experiments
            actualExperiments.forEach(experiment -> {
                assertThat(experiment.datasetId()).isEqualTo(datasetId);
            });
        }

        static Stream<Arguments> traceGuardrailsTriggeredProjectScopeProvider() {
            return Stream.of(
                    Arguments.of((Function<UUID, AlertTrigger>) projectId -> AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                            .build()),
                    Arguments.of((Function<UUID, AlertTrigger>) projectId -> AlertTrigger.builder()
                            .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                            .triggerConfigs(List.of(
                                    AlertTriggerConfig.builder()
                                            .type(AlertTriggerConfigType.SCOPE_PROJECT)
                                            .configValue(Map.of(
                                                    PROJECT_IDS_CONFIG_KEY,
                                                    JsonUtils.writeValueAsString(Set.of(projectId))))
                                            .build()))
                            .build()));
        }

        @Test
        @DisplayName("when alert is scoped via projectId column and guardrail fires from matching project, then webhook is called; from different project, webhook is not called")
        void whenGuardrailScopedByProjectIdColumn__thenWebhookFiresOnlyForMatchingProject() {
            var mock = prepareMockWorkspace();

            String projectAName = RandomStringUtils.randomAlphabetic(10);
            String projectBName = RandomStringUtils.randomAlphabetic(10);
            UUID projectAId = projectResourceClient.createProject(projectAName, mock.getLeft(), mock.getRight());
            projectResourceClient.createProject(projectBName, mock.getLeft(), mock.getRight());

            // Create alert scoped to projectA via the new projectId column (not scope:project trigger config)
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                    .build()).toBuilder()
                    .projectId(projectAId)
                    .build();

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Trigger guardrail in projectA — webhook SHOULD fire
            Trace traceA = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectAName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(traceA, mock.getLeft(), mock.getRight());

            Guardrail guardrailA = factory.manufacturePojo(Guardrail.class).toBuilder()
                    .entityId(traceA.id())
                    .secondaryId(idGenerator.generateId())
                    .projectName(projectAName)
                    .result(GuardrailResult.FAILED)
                    .build();
            guardrailsResourceClient.addBatch(List.of(guardrailA), mock.getLeft(), mock.getRight());

            verifyWebhookCalledAndGetPayload(alert);

            // Reset server and trigger guardrail in projectB — webhook should NOT fire
            externalWebhookServer.resetAll();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"status\":\"success\"}")));

            Trace traceB = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectBName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(traceB, mock.getLeft(), mock.getRight());

            Guardrail guardrailB = factory.manufacturePojo(Guardrail.class).toBuilder()
                    .entityId(traceB.id())
                    .secondaryId(idGenerator.generateId())
                    .projectName(projectBName)
                    .result(GuardrailResult.FAILED)
                    .build();
            guardrailsResourceClient.addBatch(List.of(guardrailB), mock.getLeft(), mock.getRight());

            Awaitility.await()
                    .pollDelay(java.time.Duration.ofSeconds(2))
                    .atMost(java.time.Duration.ofSeconds(3))
                    .untilAsserted(() -> {
                        var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                        assertThat(requests).isEmpty();
                    });
        }

        @Test
        @DisplayName("when alert is scoped via projectId column and prompt is created in matching project, then webhook is called; from different project, webhook is not called")
        void whenPromptCreatedScopedByProjectIdColumn__thenWebhookFiresOnlyForMatchingProject() {
            var mock = prepareMockWorkspace();

            String projectAName = RandomStringUtils.randomAlphabetic(10);
            String projectBName = RandomStringUtils.randomAlphabetic(10);
            UUID projectAId = projectResourceClient.createProject(projectAName, mock.getLeft(), mock.getRight());
            projectResourceClient.createProject(projectBName, mock.getLeft(), mock.getRight());

            // Create alert scoped to projectA via the new projectId column
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_CREATED)
                    .build()).toBuilder()
                    .projectId(projectAId)
                    .build();

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create a prompt scoped to projectA — webhook SHOULD fire
            var promptInProjectA = buildPrompt().toBuilder()
                    .projectId(projectAId)
                    .build();
            promptResourceClient.createPrompt(promptInProjectA, mock.getLeft(), mock.getRight());

            verifyWebhookCalledAndGetPayload(alert);

            // Reset server and create a prompt in projectB — webhook should NOT fire
            externalWebhookServer.resetAll();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"status\":\"success\"}")));

            var promptInProjectB = buildPrompt().toBuilder()
                    .projectName(projectBName)
                    .build();
            promptResourceClient.createPrompt(promptInProjectB, mock.getLeft(), mock.getRight());

            Awaitility.await()
                    .pollDelay(java.time.Duration.ofSeconds(2))
                    .atMost(java.time.Duration.ofSeconds(3))
                    .untilAsserted(() -> {
                        var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                        assertThat(requests).isEmpty();
                    });
        }

        @Test
        @DisplayName("when alert is scoped via projectId column and experiment finishes in matching project, then webhook is called; from different project, webhook is not called")
        void whenExperimentFinishedScopedByProjectIdColumn__thenWebhookFiresOnlyForMatchingProject() {
            var mock = prepareMockWorkspace();

            String projectAName = RandomStringUtils.randomAlphabetic(10);
            String projectBName = RandomStringUtils.randomAlphabetic(10);
            UUID projectAId = projectResourceClient.createProject(projectAName, mock.getLeft(), mock.getRight());
            projectResourceClient.createProject(projectBName, mock.getLeft(), mock.getRight());

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, mock.getLeft(), mock.getRight());

            // Create alert scoped to projectA via the new projectId column
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.EXPERIMENT_FINISHED)
                    .build()).toBuilder()
                    .projectId(projectAId)
                    .build();

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Finish experiment in projectA — webhook SHOULD fire
            var experimentA = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .projectName(projectAName)
                    .build();
            UUID experimentAId = experimentResourceClient.create(experimentA, mock.getLeft(), mock.getRight());
            experimentResourceClient.finishExperiments(Set.of(experimentAId), mock.getLeft(), mock.getRight());

            verifyWebhookCalledAndGetPayload(alert);

            // Reset server and finish experiment in projectB — webhook should NOT fire
            externalWebhookServer.resetAll();
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"status\":\"success\"}")));

            var experimentB = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .projectName(projectBName)
                    .build();
            UUID experimentBId = experimentResourceClient.create(experimentB, mock.getLeft(), mock.getRight());
            experimentResourceClient.finishExperiments(Set.of(experimentBId), mock.getLeft(), mock.getRight());

            Awaitility.await()
                    .pollDelay(java.time.Duration.ofSeconds(2))
                    .atMost(java.time.Duration.ofSeconds(3))
                    .untilAsserted(() -> {
                        var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                        assertThat(requests).isEmpty();
                    });
        }

        @Test
        @DisplayName("when spans with total cost exceed threshold, then cost alert webhook is called")
        void whenSpansWithCostExceedThreshold_thenCostAlertWebhookIsCalled() {
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create an alert with cost threshold configuration
            // Threshold: $50.00, Window: 60 seconds
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_COST, AlertTriggerConfigType.THRESHOLD_COST,
                    projectId, "50.00", "60");

            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a trace first
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create multiple spans with costs that exceed the threshold
            // Total cost: $30 + $30 = $60 (exceeds $50 threshold)
            IntStream.range(0, 2)
                    .forEach(i -> {
                        Span span = factory.manufacturePojo(Span.class).toBuilder()
                                .projectName(projectName)
                                .traceId(trace.id())
                                .totalEstimatedCost(new BigDecimal("30.00"))
                                .build();
                        spanResourceClient.createSpan(span, mock.getLeft(), mock.getRight());
                    });

            // Wait for MetricsAlertJob to run and verify webhook was called
            var payload = verifyWebhookCalledAndGetPayload(alert);

            // Verify payload contains cost metrics information
            @SuppressWarnings("unchecked")
            MetricsAlertPayload costPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

            verifyMetricsPayload(costPayload, "TRACE_COST", "60", "50", "60", projectId, projectName);

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @Test
        @DisplayName("when a span's cost is updated, then cost alert counts only the latest span version")
        void whenSpanCostUpdated_thenCostAlertCountsOnlyLatestSpanVersion() {
            var mock = prepareMockWorkspace();

            String projectName = RandomStringUtils.secure().nextAlphanumeric(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_COST, AlertTriggerConfigType.THRESHOLD_COST,
                    projectId, "50.00", "60");
            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            Span updatedSpan = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .totalEstimatedCost(new BigDecimal("30.00"))
                    .build();
            spanResourceClient.createSpan(updatedSpan, mock.getLeft(), mock.getRight());
            Span otherSpan = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .totalEstimatedCost(new BigDecimal("15.00"))
                    .build();
            spanResourceClient.createSpan(otherSpan, mock.getLeft(), mock.getRight());

            // The update writes a second row version for the span: summing both would report $85, not $55
            spanResourceClient.updateSpan(updatedSpan.id(), SpanUpdate.builder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .parentSpanId(updatedSpan.parentSpanId())
                    .totalEstimatedCost(new BigDecimal("40.00"))
                    .build(), mock.getLeft(), mock.getRight());

            var payload = verifyWebhookCalledAndGetPayload(alert);
            MetricsAlertPayload costPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

            verifyMetricsPayload(costPayload, "TRACE_COST", "55", "50", "60", projectId, projectName);

            alertResourceClient.deleteAlertBatch(BatchDelete.builder().ids(Set.of(alertId)).build(), mock.getLeft(),
                    mock.getRight(), HttpStatus.SC_NO_CONTENT);
        }

        @Test
        @DisplayName("when trace duration exceeds threshold, then latency alert webhook is called")
        void whenTraceDurationExceedsThreshold_thenLatencyAlertWebhookIsCalled() {
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create an alert with latency threshold configuration
            // Threshold: 2 seconds, Window: 60 seconds
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_LATENCY,
                    AlertTriggerConfigType.THRESHOLD_LATENCY, projectId, "2", "60");

            var alert = createAlertForEvent(alertTrigger);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a trace with duration exceeding threshold (3 seconds > 2 seconds)
            Instant endTime = Instant.now();
            Instant startTime = endTime.minus(3, ChronoUnit.SECONDS);

            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .startTime(startTime)
                    .endTime(endTime)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Wait for MetricsAlertJob to run and verify webhook was called
            var payload = verifyWebhookCalledAndGetPayload(alert);

            // Verify payload contains latency metrics information
            @SuppressWarnings("unchecked")
            MetricsAlertPayload latencyPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);

            verifyMetricsPayload(latencyPayload, "TRACE_LATENCY", "3", "2", "60", projectId, projectName);

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @Test
        @DisplayName("when alert has empty trigger configs, then job handles gracefully and continues processing valid alerts")
        void whenAlertHasEmptyTriggerConfigs_thenJobHandlesGracefullyAndContinuesProcessingValidAlerts() {
            var mock = prepareMockWorkspace();

            // Create a project
            var projectName = RandomStringUtils.secure().nextAlphanumeric(10);
            var projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create first alert with empty trigger configs (should be skipped)
            var emptyAlertTrigger = AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_COST)
                    .triggerConfigs(List.of()) // Empty configs
                    .build();
            var emptyAlert = createAlertForEvent(emptyAlertTrigger);
            var emptyAlertId = alertResourceClient.createAlert(
                    emptyAlert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create second alert with valid trigger configs (should trigger webhook)
            var validAlertTrigger = triggerWithThreshold(
                    AlertEventType.TRACE_COST,
                    AlertTriggerConfigType.THRESHOLD_COST,
                    projectId,
                    "50.00",
                    "60");
            var validAlert = createAlertForEvent(validAlertTrigger);
            var validAlertId = alertResourceClient.createAlert(
                    validAlert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create a trace first
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create multiple spans with costs that exceed the valid alert's threshold
            // Total cost: $30 + $30 = $60 (exceeds $50 threshold)
            IntStream.range(0, 2)
                    .forEach(i -> {
                        var span = factory.manufacturePojo(Span.class).toBuilder()
                                .projectName(projectName)
                                .traceId(trace.id())
                                .totalEstimatedCost(new BigDecimal("30.00"))
                                .build();
                        spanResourceClient.createSpan(span, mock.getLeft(), mock.getRight());
                    });

            // Wait for MetricsAlertJob to run and verify webhook was called
            // Note: verifyWebhookCalledAndGetPayload already asserts exactly 1 webhook was sent,
            // proving both alerts were processed (empty config skipped, valid alert triggered)
            var payload = verifyWebhookCalledAndGetPayload(validAlert);

            // Verify payload is from the valid alert, not the empty config alert
            var costPayload = JsonUtils.readValue(payload, MetricsAlertPayload.class);
            verifyMetricsPayload(
                    costPayload,
                    "TRACE_COST",
                    "60",
                    "50",
                    "60",
                    projectId,
                    projectName);

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(emptyAlertId, validAlertId))
                    .build();
            alertResourceClient.deleteAlertBatch(
                    batchDelete, mock.getLeft(), mock.getRight(), HttpStatus.SC_NO_CONTENT);
        }

        private void verifyMetricsPayload(MetricsAlertPayload payload, String eventType, String metricValue,
                String threshold, String windowSeconds, UUID projectId, String projectName) {
            assertThat(payload.eventType()).isEqualTo(eventType);

            assertThat(payload.metricValue()).isEqualTo(metricValue);
            assertThat(payload.threshold()).isEqualTo(threshold);
            assertThat(payload.windowSeconds()).isEqualTo(Long.parseLong(windowSeconds));
            assertThat(payload.projectIds()).isEqualTo(Optional.ofNullable(projectId).map(UUID::toString).orElse(""));
            assertThat(payload.projectNames()).isEqualTo(Optional.ofNullable(projectName).orElse(""));
        }

        private String verifyWebhookCalledAndGetPayload(Alert alert) {
            // Wait for the webhook event to be sent
            Awaitility.await().untilAsserted(() -> {
                var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                assertThat(requests).hasSize(1);
            });

            var actualRequest = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH))).get(0);

            String actualRequestBody = actualRequest.getBodyAsString();

            assertThat(actualRequest.header(HttpHeaders.AUTHORIZATION).firstValue())
                    .isEqualTo(BEARER_PREFIX + alert.webhook().secretToken());

            // Get sent event and verify it's payload
            WebhookEvent<Map<String, Object>> actualEvent = JsonUtils.readValue(actualRequestBody, WebhookEvent.class);
            List<Object> payloads = (List<Object>) actualEvent.getPayload().get("metadata");
            assertThat(payloads).hasSize(1);

            return JsonUtils.writeValueAsString(payloads.getFirst());
        }
    }

    private Prompt buildPrompt() {
        return PromptResourceClient.buildPrompt(factory);
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(factory);
    }

    @Nested
    @DisplayName("Test Alert Events for Native Integrations:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TestAlertEventsForNativeIntegrations {

        private WireMockServer externalWebhookServer;
        private static final String WEBHOOK_PATH = "/webhook";
        private String webhookUrl;
        private static final String ALERT_NAME = "Test Webhook Alert";
        private static final String BASE_URL = "http://localhost:5555";
        private static final String TEST_ROUTING_KEY = "routingKeyForTest";

        @BeforeAll
        void setUpAll() {
            externalWebhookServer = new WireMockServer(0);
            externalWebhookServer.start();
        }

        @AfterAll
        void tearDownAll() {
            if (externalWebhookServer != null) {
                externalWebhookServer.stop();
            }
        }

        @BeforeEach
        void setUp() {
            externalWebhookServer.resetAll();

            // Setup WireMock to return successful response
            externalWebhookServer.stubFor(post(urlEqualTo(WEBHOOK_PATH))
                    .willReturn(aResponse()
                            .withStatus(200)
                            .withHeader(HttpHeader.CONTENT_TYPE.toString(), MediaType.APPLICATION_JSON)
                            .withBody("{\"ok\":true}")));

            webhookUrl = "http://localhost:" + externalWebhookServer.port() + WEBHOOK_PATH;
        }

        private Stream<Arguments> alertTypeProvider() {
            return Stream.of(
                    Arguments.of(AlertType.SLACK),
                    Arguments.of(AlertType.PAGERDUTY));
        }

        private Alert createAlertForEvent(AlertTrigger alertTrigger, AlertType alertType) {
            var alert = generateAlert();
            var webhook = alert.webhook().toBuilder()
                    .url(webhookUrl)
                    .build();
            return alert.toBuilder()
                    .name(ALERT_NAME)
                    .webhook(webhook)
                    .alertType(alertType)
                    .triggers(List.of(alertTrigger))
                    .enabled(true)
                    .metadata(Map.of(
                            BASE_URL_METADATA_KEY, BASE_URL,
                            ROUTING_KEY_METADATA_KEY, TEST_ROUTING_KEY))
                    .build();
        }

        private <T> T verifyWebhookCalledAndGetPayload(Class<T> payloadClass) {
            // Wait for the webhook event to be sent
            Awaitility.await().untilAsserted(() -> {
                var requests = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
                assertThat(requests).hasSize(1);
            });

            var actualRequest = externalWebhookServer.findAll(postRequestedFor(urlEqualTo(WEBHOOK_PATH))).get(0);
            String actualRequestBody = actualRequest.getBodyAsString();

            return JsonUtils.readValue(actualRequestBody, payloadClass);
        }

        private void verifyPayload(AlertType alertType, int expectedEventCount,
                String expectedEventType, List<String> expectedDetailsContains) {
            switch (alertType) {
                case SLACK -> {
                    var slackPayload = verifyWebhookCalledAndGetPayload(SlackWebhookPayload.class);
                    verifySlackBlockStructure(slackPayload, expectedEventCount, expectedEventType,
                            expectedDetailsContains);
                }
                case PAGERDUTY -> {
                    var pagerDutyPayload = verifyWebhookCalledAndGetPayload(PagerDutyWebhookPayload.class);
                    verifyPagerDutyPayloadStructure(pagerDutyPayload);
                }
                default ->
                    throw new IllegalArgumentException("Unsupported alert type for alerts integration: " + alertType);
            }
        }

        private void verifySlackBlockStructure(SlackWebhookPayload slackPayload, int expectedEventCount,
                String expectedEventType, List<String> expectedDetailsContains) {
            // Verify blocks structure (3 blocks: header, summary, details)
            assertThat(slackPayload.blocks()).isNotNull();
            assertThat(slackPayload.blocks()).hasSize(3);

            // Verify header block
            SlackBlock headerBlock = slackPayload.blocks().get(0);
            assertThat(headerBlock.type()).isEqualTo("header");
            assertThat(headerBlock.text()).isNotNull();
            assertThat(headerBlock.text().type()).isEqualTo("plain_text");
            assertThat(headerBlock.text().text()).isEqualTo(ALERT_NAME);

            // Verify summary block
            SlackBlock summaryBlock = slackPayload.blocks().get(1);
            assertThat(summaryBlock.type()).isEqualTo("section");
            assertThat(summaryBlock.text()).isNotNull();
            assertThat(summaryBlock.text().type()).isEqualTo("mrkdwn");
            String summaryContent = summaryBlock.text().text();
            assertThat(summaryContent).contains("*" + expectedEventCount + "*");
            assertThat(summaryContent).contains(expectedEventType);

            // Verify details block (mainText)
            SlackBlock detailsBlock = slackPayload.blocks().get(2);
            assertThat(detailsBlock.type()).isEqualTo("section");
            assertThat(detailsBlock.text()).isNotNull();
            assertThat(detailsBlock.text().type()).isEqualTo("mrkdwn");
            String details = detailsBlock.text().text();
            assertThat(details).isNotNull();

            // Verify expected strings in details
            for (String expectedString : expectedDetailsContains) {
                assertThat(details).contains(expectedString);
            }
        }

        private void verifySlackBlockStructureWithFallback(SlackWebhookPayload slackPayload, String fallbackText) {
            // Verify last 4th block, structure (4 blocks: header, summary, details, fallback)
            assertThat(slackPayload.blocks()).isNotNull();
            assertThat(slackPayload.blocks()).hasSize(4);

            // Verify details block (truncated mainText)
            SlackBlock detailsBlock = slackPayload.blocks().get(2);
            assertThat(detailsBlock.type()).isEqualTo("section");
            assertThat(detailsBlock.text()).isNotNull();
            assertThat(detailsBlock.text().type()).isEqualTo("mrkdwn");
            String details = detailsBlock.text().text();
            assertThat(details).isNotNull();
            assertThat(details.length()).isLessThanOrEqualTo(3000);

            // Verify fallback block (when text was truncated)
            SlackBlock fallbackBlock = slackPayload.blocks().get(3);
            assertThat(fallbackBlock.type()).isEqualTo("section");
            assertThat(fallbackBlock.text()).isNotNull();
            assertThat(fallbackBlock.text().type()).isEqualTo("mrkdwn");
            assertThat(fallbackBlock.text().text()).isEqualTo(fallbackText);
        }

        private void verifyPagerDutyPayloadStructure(PagerDutyWebhookPayload pagerDutyPayload) {
            // Verify payload structure
            assertThat(pagerDutyPayload).isNotNull();
            assertThat(pagerDutyPayload.routingKey()).isEqualTo(TEST_ROUTING_KEY);
            assertThat(pagerDutyPayload.eventAction()).isEqualTo("trigger");
            assertThat(pagerDutyPayload.dedupKey()).isNotNull();

            // Verify payload content
            assertThat(pagerDutyPayload.payload()).isNotNull();
            assertThat(pagerDutyPayload.payload().summary()).isEqualTo(ALERT_NAME);
            assertThat(pagerDutyPayload.payload().source()).isEqualTo("Opik");
            assertThat(pagerDutyPayload.payload().severity()).isNotNull();
            assertThat(pagerDutyPayload.payload().timestamp()).isNotNull();
            assertThat(pagerDutyPayload.payload().customDetails()).isNotNull();
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted prompt creation event")
        void testPromptCreatedEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_CREATED)
                    .build(), alertType);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create a prompt to trigger the event
            var prompt = buildPrompt()
                    .toBuilder()
                    .projectId(null)
                    .versionCount(0L)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            var promptId = promptResourceClient.createPrompt(prompt, mock.getLeft(), mock.getRight());

            // Construct expected URL
            String expectedUrl = String.format(BASE_URL + "/%s/prompts/%s", mock.getRight(), promptId);

            // Verify webhook payload based on alert type
            verifyPayload(alertType, 1, "Prompt Created",
                    List.of("*Prompts Created:*\n", expectedUrl));
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted prompt deletion event")
        void testPromptDeletedEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_DELETED)
                    .build(), alertType);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create and delete prompts to trigger the event
            var prompt1 = buildPrompt()
                    .toBuilder()
                    .versionCount(0L)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            var promptId1 = promptResourceClient.createPrompt(prompt1, mock.getLeft(), mock.getRight());

            var prompt2 = buildPrompt()
                    .toBuilder()
                    .versionCount(0L)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            var promptId2 = promptResourceClient.createPrompt(prompt2, mock.getLeft(), mock.getRight());

            promptResourceClient.deletePromptBatch(Set.of(promptId1, promptId2), mock.getLeft(), mock.getRight());

            // Verify webhook payload based on alert type
            verifyPayload(alertType, 1, "Prompt Deleted",
                    List.of("*Deleted Prompt IDs:*", promptId1.toString(), promptId2.toString()));
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted prompt commit event")
        void testPromptCommittedEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_COMMITTED)
                    .build(), alertType);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create a prompt and commit to trigger the event
            var expectedPrompt = buildPrompt();
            var expectedPromptVersion = promptResourceClient.createPromptVersion(expectedPrompt, mock.getLeft(),
                    mock.getRight());

            // Construct expected URL
            String expectedUrl = String.format(BASE_URL + "/%s/prompts/%s?activeVersionId=%s",
                    mock.getRight(), expectedPromptVersion.promptId(), expectedPromptVersion.id());

            // Verify webhook payload based on alert type
            verifyPayload(alertType, 1, "Prompt Committed",
                    List.of("*Prompts Committed:*\n", expectedUrl));
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send error alert webhook when traces exceed error threshold")
        void testErrorAlertEvent__whenTracesExceedThreshold__thenWebhookCalled(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create alert with error threshold configuration
            // Threshold: 2 errors, Window: 60 seconds
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_ERRORS,
                    AlertTriggerConfigType.THRESHOLD_ERRORS,
                    projectId, "2", "60");

            var alert = createAlertForEvent(alertTrigger, alertType);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create traces with errors that exceed the threshold (3 > 2)
            List<Trace> tracesWithErrors = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName)
                            .usage(null)
                            .visibilityMode(null)
                            .build())
                    .toList();

            traceResourceClient.batchCreateTraces(tracesWithErrors, mock.getLeft(), mock.getRight());

            // Verify webhook was called and payload is properly formatted
            verifyPayload(alertType, 1, "Trace Error Alert",
                    List.of("Trace Errors Alert Triggered", "Current Trace Errors", "Threshold", "Time Window"));

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted trace feedback score alert event")
        void testTraceFeedbackScoreEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create a trace
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create a feedback score with value 0.85
            String feedbackScoreName = "accuracy";
            FeedbackScore feedbackScore = FeedbackScore.builder()
                    .name(feedbackScoreName)
                    .value(BigDecimal.valueOf(0.85))
                    .source(ScoreSource.SDK)
                    .build();
            traceResourceClient.feedbackScore(trace.id(), feedbackScore, mock.getRight(), mock.getLeft());

            // Create alert with feedback score threshold configuration
            // Threshold: 0.6, Window: 60 seconds, Operator: > (value 0.85 > 0.6)
            var alertTrigger = triggerWithFeedbackScoreThreshold(AlertEventType.TRACE_FEEDBACK_SCORE,
                    projectId, feedbackScoreName, "0.6", "60", MetricsAlertJob.Operator.GREATER_THAN);

            var alert = createAlertForEvent(alertTrigger, alertType);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Verify webhook was called and payload is properly formatted
            verifyPayload(alertType, 1, "Trace Feedback Score",
                    List.of("Trace Feedback Score Alert Triggered", "Current Trace Feedback Score", "Threshold",
                            "Time Window"));

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted thread feedback score alert event")
        void testThreadFeedbackScoreEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            var project = factory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, mock.getLeft(), mock.getRight());

            // Create a thread with multiple traces
            var threadId = UUID.randomUUID().toString();
            var traces = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .threadId(threadId)
                            .projectName(project.name())
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, mock.getLeft(), mock.getRight());

            // Wait for the thread to be created
            Awaitility.await().untilAsserted(() -> {
                var thread = traceResourceClient.getTraceThread(threadId, projectId, mock.getLeft(), mock.getRight());
                assertThat(thread.threadModelId()).isNotNull();
            });

            // Get the thread
            var thread = traceResourceClient.getTraceThread(threadId, projectId, mock.getLeft(), mock.getRight());

            // Close thread
            traceResourceClient.closeTraceThread(thread.id(), projectId, project.name(), mock.getLeft(),
                    mock.getRight());

            // Create a feedback score for the thread with value 0.75
            String feedbackScoreName = "helpfulness";
            var feedbackScoreBatchItem = FeedbackScoreBatchItemThread.builder()
                    .threadId(thread.id())
                    .projectName(project.name())
                    .name(feedbackScoreName)
                    .value(BigDecimal.valueOf(0.75))
                    .source(ScoreSource.SDK)
                    .build();

            traceResourceClient.threadFeedbackScores(List.of(feedbackScoreBatchItem), mock.getLeft(), mock.getRight());

            // Create alert with thread feedback score threshold configuration
            // Threshold: 0.5, Window: 60 seconds, Operator: > (value 0.75 > 0.5)
            var alertTrigger = triggerWithFeedbackScoreThreshold(AlertEventType.TRACE_THREAD_FEEDBACK_SCORE,
                    projectId, feedbackScoreName, "0.5", "60", MetricsAlertJob.Operator.GREATER_THAN);

            var alert = createAlertForEvent(alertTrigger, alertType);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Verify webhook was called and payload is properly formatted
            verifyPayload(alertType, 1, "Thread Feedback Score",
                    List.of("Thread Feedback Score Alert Triggered", "Current Thread Feedback Score", "Threshold",
                            "Time Window"));

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted guardrails triggered event")
        void testGuardrailsTriggeredEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                    .build(), alertType);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create a trace
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create guardrails for the trace
            List<Guardrail> guardrails = IntStream.range(0, 2)
                    .mapToObj(i -> factory.manufacturePojo(Guardrail.class).toBuilder()
                            .entityId(trace.id())
                            .secondaryId(idGenerator.generateId())
                            .projectName(projectName)
                            .projectId(projectId)
                            .result(GuardrailResult.FAILED)
                            .build())
                    .toList();
            guardrailsResourceClient.addBatch(guardrails, mock.getLeft(), mock.getRight());

            // Construct expected URL
            String expectedUrl = String.format(BASE_URL + "/%s/projects/%s/traces?trace=%s",
                    mock.getRight(), projectId, trace.id());

            // Verify webhook payload based on alert type
            verifyPayload(alertType, 1, "Guardrail Triggered",
                    List.of("*Traces with Guardrails Triggered:*\n", expectedUrl));
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send webhook formatted experiment finished event")
        void testExperimentFinishedEvent(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a dataset
            var dataset = buildDataset();
            UUID datasetId = datasetResourceClient.createDataset(dataset, mock.getLeft(), mock.getRight());

            // Create alert with webhook
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.EXPERIMENT_FINISHED)
                    .build(), alertType);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create experiments
            List<Experiment> experiments = IntStream.range(0, 3)
                    .mapToObj(i -> experimentResourceClient.createPartialExperiment()
                            .datasetName(dataset.name())
                            .build())
                    .toList();

            Set<UUID> experimentIds = experiments.stream()
                    .map(experiment -> experimentResourceClient.create(experiment, mock.getLeft(), mock.getRight()))
                    .collect(Collectors.toSet());

            // Finish experiments to trigger the event
            experimentResourceClient.finishExperiments(experimentIds, mock.getLeft(), mock.getRight());

            // Construct expected URLs
            var expectedDetails = new ArrayList<String>();
            expectedDetails.add("*Experiments Finished:*\n");
            experimentIds.forEach(experimentId -> {
                String expectedUrl = String.format(
                        BASE_URL + "/%s/experiments/%s/compare?experiments=%%5B%%22%s%%22%%5D",
                        mock.getRight(), datasetId, experimentId);
                expectedDetails.add(expectedUrl);
            });

            // Verify webhook payload based on alert type
            verifyPayload(alertType, 1, "Experiment Finished", expectedDetails);
        }

        @Test
        @DisplayName("Success: should send webhook with fallback block when guardrails exceed Slack text limit")
        void testGuardrailsTriggeredEventWithFallback() {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create alert with webhook for Slack only
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(AlertEventType.TRACE_GUARDRAILS_TRIGGERED)
                    .build(), AlertType.SLACK);

            alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(), HttpStatus.SC_CREATED);

            // Create guardrails for each trace
            List<Guardrail> guardrails = IntStream.range(0, 25)
                    .mapToObj(i -> {
                        Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName)
                                .usage(null)
                                .visibilityMode(null)
                                .build();
                        traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

                        return factory.manufacturePojo(Guardrail.class).toBuilder()
                                .entityId(trace.id())
                                .secondaryId(idGenerator.generateId())
                                .projectName(projectName)
                                .projectId(projectId)
                                .result(GuardrailResult.FAILED)
                                .build();
                    }).toList();

            guardrailsResourceClient.addBatch(guardrails, mock.getLeft(), mock.getRight());

            // Verify webhook was called
            var slackPayload = verifyWebhookCalledAndGetPayload(SlackWebhookPayload.class);

            String url = BASE_URL + "/" + mock.getRight() + "/projects";
            String fallbackText = String.format(
                    "Overall %d Traces with Guardrails Triggered created, you could check them here: <%s|View All>",
                    guardrails.size(), url);

            // Verify Slack payload has fallback block due to text truncation
            verifySlackBlockStructureWithFallback(slackPayload, fallbackText);
        }

        @Test
        @DisplayName("Success: should send webhook with fallback block when prompts created exceed Slack text limit")
        void testPromptCreatedEventWithFallback() throws SchedulerException {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook for Slack only
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_CREATED)
                    .build(), AlertType.SLACK);

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create many prompts to exceed Slack's 3000 character limit
            // Each prompt URL is ~120 characters, so we need ~25 prompts to exceed the limit
            int promptsCnt = 30;
            sendInOneBucket(alertId, promptsCnt, () -> {
                for (int i = 0; i < promptsCnt; i++) {
                    var prompt = buildPrompt()
                            .toBuilder()
                            .versionCount(0L)
                            .projectId(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .build();
                    promptResourceClient.createPrompt(prompt, mock.getLeft(), mock.getRight());
                }
            });

            // Verify webhook was called
            var slackPayload = verifyWebhookCalledAndGetPayload(SlackWebhookPayload.class);

            // Verify Slack payload has fallback block due to text truncation
            String url = BASE_URL + "/" + mock.getRight() + "/prompts";
            String fallbackText = String.format("Overall %d Prompts created, you could check them here: <%s|View All>",
                    promptsCnt, url);
            verifySlackBlockStructureWithFallback(slackPayload, fallbackText);
        }

        @Test
        @DisplayName("Success: should send webhook with fallback block when prompt commits exceed Slack text limit")
        void testPromptCommittedEventWithFallback() throws SchedulerException {
            // Given
            var mock = prepareMockWorkspace();

            // Create alert with webhook for Slack only
            var alert = createAlertForEvent(AlertTrigger.builder()
                    .eventType(PROMPT_COMMITTED)
                    .build(), AlertType.SLACK);

            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create many prompt commits to exceed Slack's 3000 character limit
            // Each commit URL is ~140 characters, so we need ~25 commits to exceed the limit
            int commitsCnt = 30;
            sendInOneBucket(alertId, commitsCnt, () -> {
                for (int i = 0; i < commitsCnt; i++) {
                    var prompt = buildPrompt();
                    promptResourceClient.createPromptVersion(prompt, mock.getLeft(), mock.getRight());
                }
            });

            // Verify webhook was called
            var slackPayload = verifyWebhookCalledAndGetPayload(SlackWebhookPayload.class);

            // Verify Slack payload has fallback block due to text truncation
            String url = BASE_URL + "/" + mock.getRight() + "/prompts";
            String fallbackText = String.format(
                    "Overall %d Prompts commits created, you could check them here: <%s|View All>",
                    commitsCnt, url);
            verifySlackBlockStructureWithFallback(slackPayload, fallbackText);
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send cost alert webhook when spans exceed cost threshold")
        void testCostAlertEvent__whenSpansExceedThreshold__thenWebhookCalled(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create alert with cost threshold configuration
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_COST, AlertTriggerConfigType.THRESHOLD_COST,
                    projectId, "40.00", "60");

            var alert = createAlertForEvent(alertTrigger, alertType);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a trace first
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Create spans with total cost exceeding threshold ($45 > $40)
            Span span = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .totalEstimatedCost(new BigDecimal("45.00"))
                    .build();
            spanResourceClient.createSpan(span, mock.getLeft(), mock.getRight());

            // Verify webhook was called and payload is properly formatted
            verifyPayload(alertType, 1, "Cost Alert",
                    List.of("Cost Alert Triggered", "Current Cost", "Threshold", "Time Window"));

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should send latency alert webhook when trace exceeds duration threshold")
        void testLatencyAlertEvent__whenTraceExceedsThreshold__thenWebhookCalled(AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // Create a project
            String projectName = RandomStringUtils.randomAlphabetic(10);
            UUID projectId = projectResourceClient.createProject(projectName, mock.getLeft(), mock.getRight());

            // Create alert with latency threshold configuration
            // Threshold: 1.5 seconds, Window: 60 seconds
            var alertTrigger = triggerWithThreshold(AlertEventType.TRACE_LATENCY,
                    AlertTriggerConfigType.THRESHOLD_LATENCY, projectId, "1.5", "60");

            var alert = createAlertForEvent(alertTrigger, alertType);
            var alertId = alertResourceClient.createAlert(alert, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_CREATED);

            // Create a trace with duration exceeding threshold (2.5 seconds > 1.5 seconds)
            Instant startTime = Instant.now().minus(2500, ChronoUnit.MILLIS);
            Instant endTime = Instant.now();

            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .startTime(startTime)
                    .endTime(endTime)
                    .usage(null)
                    .visibilityMode(null)
                    .build();
            traceResourceClient.createTrace(trace, mock.getLeft(), mock.getRight());

            // Verify webhook was called and payload is properly formatted
            verifyPayload(alertType, 1, "Latency Alert",
                    List.of("Latency Alert Triggered", "Current Latency", "Threshold", "Time Window"));

            var batchDelete = BatchDelete.builder()
                    .ids(Set.of(alertId))
                    .build();

            alertResourceClient.deleteAlertBatch(batchDelete, mock.getLeft(), mock.getRight(),
                    HttpStatus.SC_NO_CONTENT);
        }
    }

    @Nested
    @DisplayName("Get Webhook Examples:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetWebhookExamples {

        @ParameterizedTest
        @MethodSource("alertTypeProvider")
        @DisplayName("Success: should return webhook examples for all event types with different alert types")
        void getWebhookExamples__whenCalled__thenReturnExamplesForAllEventTypes(String testName, AlertType alertType) {
            // Given
            var mock = prepareMockWorkspace();

            // When
            var webhookExamples = alertResourceClient.getWebhookExamples(mock.getLeft(), mock.getRight(),
                    alertType, HttpStatus.SC_OK);

            // Then
            assertThat(webhookExamples).isNotNull();
            assertThat(webhookExamples.responseExamples()).isNotNull();
            assertThat(webhookExamples.responseExamples()).isNotEmpty();

            // Verify that all alert event types have examples
            assertThat(webhookExamples.responseExamples().keySet()).containsExactlyInAnyOrder(
                    AlertEventType.TRACE_ERRORS,
                    AlertEventType.TRACE_FEEDBACK_SCORE,
                    AlertEventType.TRACE_THREAD_FEEDBACK_SCORE,
                    AlertEventType.PROMPT_CREATED,
                    AlertEventType.PROMPT_COMMITTED,
                    AlertEventType.TRACE_GUARDRAILS_TRIGGERED,
                    AlertEventType.PROMPT_DELETED,
                    AlertEventType.EXPERIMENT_FINISHED,
                    AlertEventType.TRACE_COST,
                    AlertEventType.TRACE_LATENCY);

            // Verify that each example is a non-empty string
            webhookExamples.responseExamples().values().forEach(example -> {
                assertThat(example).isNotNull();
            });
        }

        private Stream<Arguments> alertTypeProvider() {
            return Stream.of(
                    Arguments.of("alertType is null (defaults to GENERAL)", null),
                    Arguments.of("alertType is GENERAL", AlertType.GENERAL),
                    Arguments.of("alertType is SLACK", AlertType.SLACK),
                    Arguments.of("alertType is PAGERDUTY", AlertType.PAGERDUTY));
        }
    }

    private Pair<String, String> prepareMockWorkspace() {
        String workspaceName = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();

        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        // Mock the workspace name endpoint for AlertWebhookSender
        wireMock.server().stubFor(
                get(urlPathEqualTo("/internal/workspaces/workspace-name"))
                        .withQueryParam("id", equalTo(workspaceId))
                        .willReturn(aResponse()
                                .withStatus(200)
                                .withBody(workspaceName)));

        return Pair.of(apiKey, workspaceName);
    }

    private void compareAlerts(Alert expected, Alert actual, boolean decryptSecretToken) {
        AlertAssertions.assertAlerts(expected, actual, decryptSecretToken);
    }

    private Alert generateAlert() {
        return generateAlert(factory);
    }

    static Alert generateAlert(PodamFactory podamFactory) {
        var alert = podamFactory.manufacturePojo(Alert.class);

        var webhook = alert.webhook().toBuilder()
                .createdBy(null)
                .createdAt(null)
                .secretToken(UUID.randomUUID().toString())
                .build();

        var triggers = alert.triggers().stream()
                .map(trigger -> {
                    var configs = Optional.ofNullable(trigger.triggerConfigs())
                            .map(list -> list.stream()
                                    .map(AlertResourceTest::sanitizeTriggerConfig)
                                    .toList())
                            .orElse(null);
                    // Replace TRACE_COST and TRACE_LATENCY with TRACE_ERRORS for test assertion purposes
                    // This is needed because metrics-based alerts (cost/latency) are processed by MetricsAlertJob
                    // rather than AlertJob, so we normalize them to TRACE_ERRORS for consistent test validation
                    return trigger.toBuilder()
                            .triggerConfigs(configs)
                            .eventType(MetricsAlertJob.SUPPORTED_EVENT_TYPES.contains(trigger.eventType())
                                    ? PROMPT_CREATED
                                    : trigger.eventType())
                            .createdBy(null)
                            .createdAt(null)
                            .build();
                })
                .toList();

        return alert.toBuilder()
                .webhook(webhook)
                .createdBy(null)
                .createdAt(null)
                .projectId(null)
                .triggers(triggers)
                .build();
    }

    private static AlertTriggerConfig sanitizeTriggerConfig(AlertTriggerConfig config) {
        var builder = config.toBuilder()
                .createdBy(null)
                .createdAt(null)
                .groupIndex(null);
        if (config.type() == AlertTriggerConfigType.SCOPE_PROJECT
                && config.configValue() != null
                && config.configValue().containsKey(AlertTriggerConfig.PROJECT_IDS_CONFIG_KEY)) {
            var fixedConfigValue = new HashMap<>(config.configValue());
            fixedConfigValue.put(
                    AlertTriggerConfig.PROJECT_IDS_CONFIG_KEY,
                    JsonUtils.writeValueAsString(List.of(UUID.randomUUID())));
            builder.configValue(fixedConfigValue);
        }
        return builder.build();
    }

    private Alert generateAlertForProject(UUID projectId) {
        return generateAlertForProject(factory, projectId);
    }

    static Alert generateAlertForProject(PodamFactory podamFactory, UUID projectId) {
        var base = generateAlert(podamFactory);
        var filteredTriggers = base.triggers().stream()
                .map(t -> t.toBuilder()
                        .triggerConfigs(t.triggerConfigs().stream()
                                .filter(c -> c.type() != AlertTriggerConfigType.SCOPE_PROJECT)
                                .toList())
                        .build())
                .toList();
        return base.toBuilder()
                .projectId(projectId)
                .triggers(filteredTriggers)
                .build();
    }

    private Alert generateAlertUpdate(Alert existingAlert) {
        var alert = generateAlert();

        var webhook = alert.webhook().toBuilder()
                .id(existingAlert.webhook().id())
                .build();

        // add one new trigger, update one existing trigger, keep one existing trigger unchanged
        var unchangedTrigger = existingAlert.triggers().get(0);
        var newTrigger = alert.triggers().get(0);
        var updatedTrigger = generateAlertTriggerUpdate(existingAlert.triggers().get(1), alert.triggers().get(1));

        return alert.toBuilder()
                .id(existingAlert.id())
                .webhook(webhook)
                .triggers(List.of(unchangedTrigger, newTrigger, updatedTrigger))
                .build();
    }

    private AlertTrigger stripScopeProjectConfigs(AlertTrigger trigger) {
        return trigger.toBuilder()
                .triggerConfigs(trigger.triggerConfigs().stream()
                        .filter(c -> c.type() != AlertTriggerConfigType.SCOPE_PROJECT)
                        .toList())
                .build();
    }

    private AlertTrigger generateAlertTriggerUpdate(AlertTrigger existingTrigger, AlertTrigger updatedTrigger) {
        // add one new config, update one existing config, keep one existing config unchanged

        var existingConfigs = existingTrigger.triggerConfigs();
        var newConfigs = updatedTrigger.triggerConfigs();

        var unchangedConfig = existingConfigs.get(0);
        var newConfig = newConfigs.get(0);

        // Podam decides how many configs a trigger gets, so a second one is not guaranteed and this threw
        // whenever the draw came up short. With only one on either side there is nothing to update in
        // place: keep one and add one, rather than reusing an id already taken by unchangedConfig.
        List<AlertTriggerConfig> triggerConfigs;
        if (existingConfigs.size() > 1 && newConfigs.size() > 1) {
            var updatedConfig = newConfigs.get(1).toBuilder()
                    .id(existingConfigs.get(1).id())
                    .build();
            triggerConfigs = List.of(unchangedConfig, newConfig, updatedConfig);
        } else {
            triggerConfigs = List.of(unchangedConfig, newConfig);
        }

        return updatedTrigger.toBuilder()
                .id(existingTrigger.id())
                .alertId(existingTrigger.alertId())
                .triggerConfigs(triggerConfigs)
                .build();
    }

    private void findAlertsAndAssertPage(List<Alert> expectedAlerts, String apiKey, String workspaceName,
            int expectedTotal, int page, List<SortingField> sortingFields, List<AlertFilter> filters,
            boolean decryptSecretToken) {

        // Always add size parameter - default to expectedAlerts.size() if not 0
        int size = expectedAlerts.isEmpty() ? 10 : expectedAlerts.size();

        var alertPage = alertResourceClient.findAlerts(apiKey, workspaceName, page, size, sortingFields, filters,
                HttpStatus.SC_OK);

        assertThat(alertPage.total()).isEqualTo(expectedTotal);
        assertThat(alertPage.content()).hasSize(expectedAlerts.size());
        assertThat(alertPage.page()).isEqualTo(page);
        assertThat(alertPage.size()).isEqualTo(expectedAlerts.size());

        assertSortableFields(alertPage);

        for (int i = 0; i < alertPage.content().size(); i++) {
            compareAlerts(expectedAlerts.get(i), alertPage.content().get(i), decryptSecretToken);
        }
    }

    private static void assertSortableFields(Alert.AlertPage alertPage) {
        assertThat(alertPage.sortableBy()).contains(
                SortableFields.ID,
                SortableFields.NAME,
                SortableFields.CREATED_AT,
                SortableFields.LAST_UPDATED_AT,
                SortableFields.CREATED_BY,
                SortableFields.LAST_UPDATED_BY,
                SortableFields.WEBHOOK_URL);
    }

    private static AlertTrigger triggerWithThreshold(AlertEventType eventType, AlertTriggerConfigType configType,
            UUID projectId, String threshold, String window) {
        List<AlertTriggerConfig> triggerConfigs = new ArrayList<>();
        triggerConfigs.add(AlertTriggerConfig.builder()
                .type(configType)
                .configValue(Map.of(
                        THRESHOLD_CONFIG_KEY, threshold,
                        WINDOW_CONFIG_KEY, window))
                .build());
        if (projectId != null) {
            triggerConfigs.add(AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .configValue(Map.of(
                            PROJECT_IDS_CONFIG_KEY,
                            JsonUtils.writeValueAsString(Set.of(projectId))))
                    .build());
        }
        return AlertTrigger.builder()
                .eventType(eventType)
                .triggerConfigs(triggerConfigs)
                .build();
    }

    private record GroupedScoreSpec(Integer groupIndex, String name, String threshold, String window,
            MetricsAlertJob.Operator operator) {
    }

    private static AlertTrigger feedbackScoreTriggerWithGroups(AlertEventType eventType, UUID projectId,
            List<GroupedScoreSpec> specs) {
        List<AlertTriggerConfig> configs = new ArrayList<>(specs.stream()
                .map(s -> AlertTriggerConfig.builder()
                        .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                        .groupIndex(s.groupIndex())
                        .configValue(Map.of(
                                NAME_CONFIG_KEY, s.name(),
                                THRESHOLD_CONFIG_KEY, s.threshold(),
                                WINDOW_CONFIG_KEY, s.window(),
                                OPERATOR_CONFIG_KEY, s.operator().getValue()))
                        .build())
                .toList());
        if (projectId != null) {
            configs.add(AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .configValue(Map.of(PROJECT_IDS_CONFIG_KEY,
                            JsonUtils.writeValueAsString(Set.of(projectId))))
                    .build());
        }
        return AlertTrigger.builder()
                .eventType(eventType)
                .triggerConfigs(configs)
                .build();
    }

    private static AlertTrigger triggerWithFeedbackScoreThreshold(AlertEventType eventType, UUID projectId,
            String feedbackScoreName, String threshold, String window,
            MetricsAlertJob.Operator operator) {
        List<AlertTriggerConfig> triggerConfigs = new ArrayList<>();
        triggerConfigs.add(AlertTriggerConfig.builder()
                .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                .configValue(Map.of(
                        NAME_CONFIG_KEY, "non_existent_metric",
                        THRESHOLD_CONFIG_KEY, threshold,
                        WINDOW_CONFIG_KEY, window,
                        OPERATOR_CONFIG_KEY, operator.getValue()))
                .build());
        triggerConfigs.add(AlertTriggerConfig.builder()
                .type(AlertTriggerConfigType.THRESHOLD_FEEDBACK_SCORE)
                .configValue(Map.of(
                        NAME_CONFIG_KEY, feedbackScoreName,
                        THRESHOLD_CONFIG_KEY, threshold,
                        WINDOW_CONFIG_KEY, window,
                        OPERATOR_CONFIG_KEY, operator.getValue()))
                .build());
        if (projectId != null) {
            triggerConfigs.add(AlertTriggerConfig.builder()
                    .type(AlertTriggerConfigType.SCOPE_PROJECT)
                    .configValue(Map.of(
                            PROJECT_IDS_CONFIG_KEY,
                            JsonUtils.writeValueAsString(Set.of(projectId))))
                    .build());
        }
        return AlertTrigger.builder()
                .eventType(eventType)
                .triggerConfigs(triggerConfigs)
                .build();
    }
}
