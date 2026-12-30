package com.comet.opik.domain.retention;

import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.RetentionRuleResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.retention.RetentionPeriod;
import com.comet.opik.domain.EntityType;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.TraceDAO;
import com.comet.opik.domain.ailabels.AiLabel;
import com.comet.opik.domain.ailabels.AiLabelStatus;
import com.comet.opik.domain.ailabels.AiLabelStatusDAO;
import com.comet.opik.domain.ailabels.AiLabelsDAO;
import com.comet.opik.domain.evaluators.JudgeAnswer;
import com.comet.opik.domain.evaluators.JudgeScoreVersionDAO;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicVector;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TopicsTestContainers;
import com.comet.opik.domain.topics.TraceTopic;
import com.comet.opik.domain.topics.TraceTopicsDAO;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class RetentionPolicyServiceTest {

    private static final String API_KEY = "apiKey-" + UUID.randomUUID();
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(32);
    private static final String PROJECT_NAME = "project-" + RandomStringUtils.secure().nextAlphanumeric(32);

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        TopicsTestContainers.startAndMigrate(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER,
                MigrationUtils::runClickhouseDbMigration);

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);

        var contextConfig = TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .customConfigs(List.of(
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.enabled", "true"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.executionsPerDay", "48"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.enabled", "true"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.smallThreshold", "10000"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.largeThreshold", "100000"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.smallBatchSize", "200"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.mediumBatchSize", "10"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.mediumChunkDays", "7"),
                        new TestDropwizardAppExtensionUtils.CustomConfig("retention.catchUp.largeChunkDays", "1"),
                        // Seeds traces with backdated ids (retention scenarios); ingestion-window validation
                        // would reject them, so disable it for this suite.
                        new TestDropwizardAppExtensionUtils.CustomConfig("uuidValidation.enabled", "false")))
                .build();

        app = newTestDropwizardAppExtension(contextConfig);
    }

    private RetentionRuleResourceClient retentionClient;
    private TraceResourceClient traceClient;
    private SpanResourceClient spanClient;
    private ExperimentResourceClient experimentClient;
    private RetentionPolicyService retentionPolicyService;
    private RetentionCatchUpService catchUpService;
    private RetentionEstimationService estimationService;
    private TransactionTemplateAsync templateAsync;
    private IdGenerator idGenerator;
    private AiLabelsDAO aiLabelsDAO;
    private AiLabelStatusDAO aiLabelStatusDAO;
    private TopicVectorsDAO topicVectorsDAO;
    private TraceTopicsDAO traceTopicsDAO;
    private JudgeScoreVersionDAO judgeScoreVersionDAO;

    @BeforeAll
    void beforeAll(ClientSupport client, @Jit RetentionPolicyService retentionPolicyService,
            @Jit RetentionCatchUpService catchUpService, @Jit RetentionEstimationService estimationService,
            TransactionTemplateAsync templateAsync, IdGenerator idGenerator, @Jit AiLabelsDAO aiLabelsDAO,
            @Jit AiLabelStatusDAO aiLabelStatusDAO, @Jit TopicVectorsDAO topicVectorsDAO,
            @Jit TraceTopicsDAO traceTopicsDAO,
            @Jit JudgeScoreVersionDAO judgeScoreVersionDAO) {
        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);

        this.retentionPolicyService = retentionPolicyService;
        this.estimationService = estimationService;
        this.catchUpService = catchUpService;
        this.templateAsync = templateAsync;
        this.idGenerator = idGenerator;
        this.aiLabelsDAO = aiLabelsDAO;
        this.aiLabelStatusDAO = aiLabelStatusDAO;
        this.topicVectorsDAO = topicVectorsDAO;
        this.traceTopicsDAO = traceTopicsDAO;
        this.judgeScoreVersionDAO = judgeScoreVersionDAO;
        this.retentionClient = new RetentionRuleResourceClient(client, baseURI);
        this.traceClient = new TraceResourceClient(client, baseURI);
        this.spanClient = new SpanResourceClient(client, baseURI);
        this.experimentClient = new ExperimentResourceClient(client, baseURI, PodamFactoryUtils.newPodamFactory());
    }

    @Nested
    @DisplayName("Retention cycle execution")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RetentionCycleExecution {

        private static final String TEST_WORKSPACE_NAME = "workspace-"
                + RandomStringUtils.secure().nextAlphanumeric(32);

        /**
         * Workspace ID that falls in fraction 0's range (starts with 00-05)
         */
        private static final String WORKSPACE_ID = "00000001-0000-0000-0000-000000000000";

        @BeforeAll
        void beforeAll() {
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, TEST_WORKSPACE_NAME, WORKSPACE_ID, USER);
        }

        @Test
        @DisplayName("Deletes expired traces and spans, keeps recent data")
        void deletesExpiredDataAndKeepsRecentData() {
            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D).build();
            retentionClient.createAndGet(rule, API_KEY, TEST_WORKSPACE_NAME);

            Instant now = Instant.now();
            // Old data within the 3-day sliding window: 15 days ago (14d retention + 1d inside window)
            Instant oldTime = now.minus(15, ChronoUnit.DAYS);
            Instant recentTime = now.minus(5, ChronoUnit.DAYS);

            UUID oldTraceId = idGenerator.generateId(oldTime);
            UUID oldSpanId = idGenerator.generateId(oldTime);
            UUID recentTraceId = idGenerator.generateId(recentTime);
            UUID recentSpanId = idGenerator.generateId(recentTime);

            createTestTrace(oldTraceId, API_KEY, TEST_WORKSPACE_NAME);
            createTestSpan(oldSpanId, oldTraceId, API_KEY, TEST_WORKSPACE_NAME);

            createTestTrace(recentTraceId, API_KEY, TEST_WORKSPACE_NAME);
            createTestSpan(recentSpanId, recentTraceId, API_KEY, TEST_WORKSPACE_NAME);

            // Wait for async writes to reach ClickHouse before verifying
            waitForRows("traces", WORKSPACE_ID, 2);
            waitForRows("spans", WORKSPACE_ID, 2);

            // Execute retention cycle for fraction 0 (our workspace falls in this range)
            retentionPolicyService.executeRetentionCycle(0, now).block();

            // Verify: old traces/spans deleted, recent data kept
            assertThat(countRows("traces", WORKSPACE_ID)).isEqualTo(1);
            assertThat(countRows("spans", WORKSPACE_ID)).isEqualTo(1);

            // Verify the remaining rows are the recent ones
            assertThat(countRowsById("traces", recentTraceId)).isEqualTo(1);
            assertThat(countRowsById("spans", recentSpanId)).isEqualTo(1);
        }

        @Test
        @DisplayName("No rules in range - no deletions")
        void noRulesInRange_noDeletes() {
            String farWsId = "ff000001-0000-0000-0000-000000000000";
            String farApiKey = UUID.randomUUID().toString();
            String farWsName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String farUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), farApiKey, farWsName, farWsId, farUser);

            UUID traceId = idGenerator.generateId(Instant.now().minus(30, ChronoUnit.DAYS));
            createTestTrace(traceId, farApiKey, farWsName);
            waitForRows("traces", farWsId, 1);

            // Execute fraction 47 - no retention rules exist for this workspace
            retentionPolicyService.executeRetentionCycle(47, Instant.now()).block();

            assertThat(countRows("traces", farWsId)).isEqualTo(1);
        }

        @Test
        @DisplayName("The last fraction is open-ended: a workspace whose id is at the top of the id space gets its "
                + "cycle")
        void lastFractionCoversTheTopOfTheIdSpace() {
            var wsId = "ff%s".formatted(idGenerator.generateId().toString().substring(2));
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);
            retentionClient.createAndGet(retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build(),
                    API_KEY, wsName);

            Instant now = Instant.now();
            var oldTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            var recentTraceId = idGenerator.generateId(now.minus(30, ChronoUnit.DAYS));
            createTestTraces(List.of(oldTraceId, recentTraceId), API_KEY, wsName);
            waitForRows("traces", wsId, 2);

            retentionPolicyService.executeRetentionCycle(47, now).block();

            assertThat(countRowsById("traces", oldTraceId)).isZero();
            assertThat(countRowsById("traces", recentTraceId)).isOne();
        }

        @Test
        @DisplayName("Unlimited retention rules are ignored")
        void unlimitedRetentionRulesAreIgnored() {
            String unlimitedWsId = "00000002-0000-0000-0000-000000000000";
            String unlimitedApiKey = UUID.randomUUID().toString();
            String unlimitedWsName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String unlimitedUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), unlimitedApiKey, unlimitedWsName, unlimitedWsId,
                    unlimitedUser);

            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.UNLIMITED).build();
            retentionClient.createAndGet(rule, unlimitedApiKey, unlimitedWsName);

            UUID traceId = idGenerator.generateId(Instant.now().minus(500, ChronoUnit.DAYS));
            createTestTrace(traceId, unlimitedApiKey, unlimitedWsName);
            waitForRows("traces", unlimitedWsId, 1);

            retentionPolicyService.executeRetentionCycle(0, Instant.now()).block();

            // Data should still be there - unlimited means no deletion
            assertThat(countRows("traces", unlimitedWsId)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Actual ClickHouse deletion verification")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeletionVerification {

        private static final String WS_DELETION = "00000003-0000-0000-0000-000000000000";
        private static final String WS_DELETION_API_KEY = UUID.randomUUID().toString();
        private static final String WS_DELETION_NAME = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
        private static final String WS_DELETION_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);

        @BeforeAll
        void setUp() {
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), WS_DELETION_API_KEY, WS_DELETION_NAME,
                    WS_DELETION, WS_DELETION_USER);
        }

        @Test
        @DisplayName("Deletion removes only traces/spans older than cutoff")
        void deletesOnlyOldRowsAcrossAllTables() {
            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build();
            retentionClient.createAndGet(rule, WS_DELETION_API_KEY, WS_DELETION_NAME);

            Instant now = Instant.now();
            // 61 days old: within the 3-day window past 60d cutoff
            Instant oldTime = now.minus(61, ChronoUnit.DAYS);
            Instant recentTime = now.minus(30, ChronoUnit.DAYS);

            UUID oldTraceId = idGenerator.generateId(oldTime);
            UUID oldSpanId = idGenerator.generateId(oldTime);
            UUID recentTraceId = idGenerator.generateId(recentTime);
            UUID recentSpanId = idGenerator.generateId(recentTime);

            // Old data (61 days old > 60 day retention -> deleted)
            createTestTrace(oldTraceId, WS_DELETION_API_KEY, WS_DELETION_NAME);
            createTestSpan(oldSpanId, oldTraceId, WS_DELETION_API_KEY, WS_DELETION_NAME);

            // Recent data (30 days old < 60 day retention -> kept)
            createTestTrace(recentTraceId, WS_DELETION_API_KEY, WS_DELETION_NAME);
            createTestSpan(recentSpanId, recentTraceId, WS_DELETION_API_KEY, WS_DELETION_NAME);

            waitForRows("traces", WS_DELETION, 2);
            waitForRows("spans", WS_DELETION, 2);

            retentionPolicyService.executeRetentionCycle(0, now).block();

            // Only recent traces/spans remain
            assertThat(countRows("traces", WS_DELETION)).isEqualTo(1);
            assertThat(countRows("spans", WS_DELETION)).isEqualTo(1);

            assertThat(countRowsById("traces", recentTraceId)).isEqualTo(1);
            assertThat(countRowsById("spans", recentSpanId)).isEqualTo(1);
            assertThat(countRowsById("traces", oldTraceId)).isZero();
            assertThat(countRowsById("spans", oldSpanId)).isZero();
        }

        @Test
        @DisplayName("Deletion does not touch rows in other workspaces")
        void deletionIsScopedToTargetWorkspaces() {
            String otherWsId = "00000004-0000-0000-0000-000000000000";
            String otherApiKey = UUID.randomUUID().toString();
            String otherWsName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String otherUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), otherApiKey, otherWsName, otherWsId, otherUser);

            Instant oldTime = Instant.now().minus(61, ChronoUnit.DAYS);

            // Insert old data in the OTHER workspace (no retention rule)
            UUID otherTraceId = idGenerator.generateId(oldTime);
            UUID otherSpanId = idGenerator.generateId(oldTime);
            createTestTrace(otherTraceId, otherApiKey, otherWsName);
            createTestSpan(otherSpanId, otherTraceId, otherApiKey, otherWsName);
            waitForRows("traces", otherWsId, 1);
            waitForRows("spans", otherWsId, 1);

            retentionPolicyService.executeRetentionCycle(0, Instant.now()).block();

            // Other workspace data should be untouched
            assertThat(countRows("traces", otherWsId)).isEqualTo(1);
            assertThat(countRows("spans", otherWsId)).isEqualTo(1);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class WeekBoundary {

        // Monday is excluded: a row one day before a Monday cutoff falls in the previous ISO week.
        @EnumSource(value = DayOfWeek.class, names = {"MONDAY"}, mode = EnumSource.Mode.EXCLUDE)
        @ParameterizedTest
        void deletesRowSharingTheCutoffWeek(DayOfWeek cutoffDay) {
            // Random, isolated workspace; the cycle below derives the fraction this id falls into so it runs
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var wsId = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);

            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build();
            retentionClient.createAndGet(rule, API_KEY, wsName);

            // Pin the cutoff to cutoffDay so a row one day older shares its ISO week (same Monday). This exercises
            // the sweep's upper week bound — the Date32 week of id_at below addWeeks(the cutoff's Date32 week, 1) —
            // so the row must still be deleted regardless of where in the week the cutoff lands.
            var cutoffDate = LocalDate.now(ZoneOffset.UTC).minusDays(90)
                    .with(TemporalAdjusters.previousOrSame(cutoffDay));
            var now = cutoffDate.plusDays(RetentionPeriod.BASE_60D.getDays())
                    .atStartOfDay(ZoneOffset.UTC).toInstant();
            var cutoff = cutoffDate.atStartOfDay(ZoneOffset.UTC).toInstant();

            // One day before the cutoff: inside the 3-day sliding window and in the cutoff's own week.
            var sameWeekOldTraceId = idGenerator.generateId(cutoff.minus(1, ChronoUnit.DAYS));
            createTestTrace(sameWeekOldTraceId, API_KEY, wsName);
            waitForRows("traces", wsId, 1);

            // The cycle processes one workspace-id fraction at a time: run the one this random workspace falls into.
            retentionPolicyService.executeRetentionCycle(fractionOf(wsId), now).block();

            assertThat(countRows("traces", wsId)).isZero();
            assertThat(countRowsById("traces", sameWeekOldTraceId)).isZero();
        }
    }

    @Nested
    @DisplayName("SpanDAO retention keys off trace_id, not the span id")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanRetentionTraceIdOnly {

        /**
         * Drives a full retention cycle and asserts a span whose own {@code id} is a much later ISO week than its
         * {@code trace_id} is still deleted — purely on {@code trace_id}. The span's {@code id} (and thus the future
         * partition column {@code id_at}) is client-assigned and can lag its {@code trace_id}'s week, which is why
         * {@code SpanDAO}'s retention paths carry no week bound on {@code id_at} at all — whatever the expression's
         * width, since the objection is which column the sweep's range keys on. This test fails if one is introduced,
         * since it would exclude the late-id span from the sweep.
         */
        @Test
        @DisplayName("Retention cycle deletes a span whose id is a later week than its trace_id")
        void retentionCycleDeletesSpanWithLateIdKeyedOnTraceId() {
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var wsId = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);

            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build();
            retentionClient.createAndGet(rule, API_KEY, wsName);

            Instant now = Instant.now();

            // Deletable: trace_id 61d old (past the 60d cutoff, inside the sliding window), but the span's own id is
            // only 5d old — a much later ISO week, the case an upper week bound on id_at would have excluded.
            var oldTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            var lateSpanId = idGenerator.generateId(now.minus(5, ChronoUnit.DAYS));
            createTestTrace(oldTraceId, API_KEY, wsName);
            createTestSpan(lateSpanId, oldTraceId, API_KEY, wsName);

            // Survivor: trace_id after the cutoff (3d old) must be kept.
            var recentTraceId = idGenerator.generateId(now.minus(3, ChronoUnit.DAYS));
            var recentSpanId = idGenerator.generateId(now.minus(3, ChronoUnit.DAYS));
            createTestTrace(recentTraceId, API_KEY, wsName);
            createTestSpan(recentSpanId, recentTraceId, API_KEY, wsName);

            waitForRows("spans", wsId, 2);

            retentionPolicyService.executeRetentionCycle(fractionOf(wsId), now).block();

            assertThat(countRowsById("spans", lateSpanId)).isZero();
            assertThat(countRowsById("spans", recentSpanId)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Rule priority resolution")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RulePriorityResolution {

        private static final String WS_PRIORITY = "00000005-0000-0000-0000-000000000000";
        private static final String WS_PRIORITY_API_KEY = UUID.randomUUID().toString();
        private static final String WS_PRIORITY_NAME = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
        private static final String WS_PRIORITY_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);

        @BeforeAll
        void setUp() {
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), WS_PRIORITY_API_KEY, WS_PRIORITY_NAME,
                    WS_PRIORITY, WS_PRIORITY_USER);
        }

        @Test
        @DisplayName("Workspace rule takes priority over organization rule")
        void workspaceRuleTakesPriorityOverOrgRule() {
            // Org rule: 400 days (very permissive)
            var orgRule = retentionClient.buildOrganizationRule(RetentionPeriod.EXTENDED_400D).build();
            retentionClient.createAndGet(orgRule, WS_PRIORITY_API_KEY, WS_PRIORITY_NAME);

            // Workspace rule: 14 days (restrictive) - should win
            var wsRule = retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D).build();
            retentionClient.createAndGet(wsRule, WS_PRIORITY_API_KEY, WS_PRIORITY_NAME);

            Instant now = Instant.now();

            // 15 days old: within 3-day window past 14d cutoff, outside workspace rule
            UUID traceId15d = idGenerator.generateId(now.minus(15, ChronoUnit.DAYS));
            createTestTrace(traceId15d, WS_PRIORITY_API_KEY, WS_PRIORITY_NAME);

            // 5 days old: within both rules
            UUID traceId5d = idGenerator.generateId(now.minus(5, ChronoUnit.DAYS));
            createTestTrace(traceId5d, WS_PRIORITY_API_KEY, WS_PRIORITY_NAME);
            waitForRows("traces", WS_PRIORITY, 2);

            retentionPolicyService.executeRetentionCycle(0, now).block();

            // Workspace rule (14d) wins: 15-day trace deleted, 5-day trace kept
            assertThat(countRows("traces", WS_PRIORITY)).isEqualTo(1);
            assertThat(countRowsById("traces", traceId5d)).isEqualTo(1);
            assertThat(countRowsById("traces", traceId15d)).isZero();
        }

        @Test
        @DisplayName("Organization rule applies when no workspace rule exists")
        void orgRuleAppliesWhenNoWorkspaceRule() {
            String wsOnlyOrg = "00000006-0000-0000-0000-000000000000";
            String wsOnlyOrgApiKey = UUID.randomUUID().toString();
            String wsOnlyOrgName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String wsOnlyOrgUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), wsOnlyOrgApiKey, wsOnlyOrgName,
                    wsOnlyOrg, wsOnlyOrgUser);

            // Only org rule: 60 days
            var orgRule = retentionClient.buildOrganizationRule(RetentionPeriod.BASE_60D).build();
            retentionClient.createAndGet(orgRule, wsOnlyOrgApiKey, wsOnlyOrgName);

            Instant now = Instant.now();

            // 61 days old: within sliding window, outside org rule (60d)
            UUID oldTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            createTestTrace(oldTraceId, wsOnlyOrgApiKey, wsOnlyOrgName);

            // 30 days old: within org rule (60d)
            UUID recentTraceId = idGenerator.generateId(now.minus(30, ChronoUnit.DAYS));
            createTestTrace(recentTraceId, wsOnlyOrgApiKey, wsOnlyOrgName);
            waitForRows("traces", wsOnlyOrg, 2);

            retentionPolicyService.executeRetentionCycle(0, now).block();

            // Org rule (60d) applies: old trace deleted, recent trace kept
            assertThat(countRows("traces", wsOnlyOrg)).isEqualTo(1);
            assertThat(countRowsById("traces", recentTraceId)).isEqualTo(1);
        }

        @Test
        @DisplayName("Multiple workspaces with different retention periods are handled correctly")
        void multipleWorkspacesDifferentRetention() {
            String ws14d = "00000007-0000-0000-0000-000000000000";
            String ws14dApiKey = UUID.randomUUID().toString();
            String ws14dName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String ws14dUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), ws14dApiKey, ws14dName, ws14d, ws14dUser);

            String ws400d = "00000008-0000-0000-0000-000000000000";
            String ws400dApiKey = UUID.randomUUID().toString();
            String ws400dName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String ws400dUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), ws400dApiKey, ws400dName, ws400d, ws400dUser);

            // ws14d: strict 14-day retention
            retentionClient.createAndGet(
                    retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D).build(),
                    ws14dApiKey, ws14dName);

            // ws400d: lenient 400-day retention
            retentionClient.createAndGet(
                    retentionClient.buildWorkspaceRule(RetentionPeriod.EXTENDED_400D).build(),
                    ws400dApiKey, ws400dName);

            Instant now = Instant.now();

            // 15-day old trace in both workspaces (within 3-day window for 14d retention)
            UUID trace14d = idGenerator.generateId(now.minus(15, ChronoUnit.DAYS));
            UUID trace400d = idGenerator.generateId(now.minus(15, ChronoUnit.DAYS));
            createTestTrace(trace14d, ws14dApiKey, ws14dName);
            createTestTrace(trace400d, ws400dApiKey, ws400dName);
            waitForRows("traces", ws14d, 1);
            waitForRows("traces", ws400d, 1);

            retentionPolicyService.executeRetentionCycle(0, now).block();

            // ws14d: 15 days > 14 day retention -> deleted
            assertThat(countRows("traces", ws14d)).isZero();

            // ws400d: 15 days < 400 day retention -> kept
            assertThat(countRows("traces", ws400d)).isEqualTo(1);
        }

        @Test
        @DisplayName("Disabled rules are not executed")
        void disabledRulesNotExecuted() {
            String wsDisabled = "00000009-0000-0000-0000-000000000000";
            String wsDisabledApiKey = UUID.randomUUID().toString();
            String wsDisabledName = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
            String wsDisabledUser = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), wsDisabledApiKey, wsDisabledName,
                    wsDisabled, wsDisabledUser);

            // Create and then deactivate
            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D).build();
            var created = retentionClient.createAndGet(rule, wsDisabledApiKey, wsDisabledName);
            retentionClient.deactivate(created.id(), wsDisabledApiKey, wsDisabledName);

            UUID oldTraceId = idGenerator.generateId(Instant.now().minus(15, ChronoUnit.DAYS));
            createTestTrace(oldTraceId, wsDisabledApiKey, wsDisabledName);
            waitForRows("traces", wsDisabled, 1);

            retentionPolicyService.executeRetentionCycle(0, Instant.now()).block();

            // Data should still be there - rule was deactivated
            assertThat(countRows("traces", wsDisabled)).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Catch-up job")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CatchUpJob {

        // No-apply workspace: applyToPast=false, catch-up should be marked done immediately
        private static final String WS_NOAPPLY = "0000000c-0000-0000-0000-000000000000";
        private static final String WS_NOAPPLY_API_KEY = UUID.randomUUID().toString();
        private static final String WS_NOAPPLY_NAME = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
        private static final String WS_NOAPPLY_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);

        // NOTE: The TOO_MANY_ROWS / large workspace / scouting paths are tested in
        // RetentionRuleServiceVelocityTest using mocked DAOs, because ClickHouse's
        // max_rows_to_read profile setting also blocks normal INSERT/SELECT operations.

        @BeforeAll
        void setUp() {
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), WS_NOAPPLY_API_KEY, WS_NOAPPLY_NAME,
                    WS_NOAPPLY, WS_NOAPPLY_USER);
        }

        @Test
        @DisplayName("applyToPast=false marks catch-up as done immediately")
        void noApplyToPast_catchUpDoneImmediately() {
            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D)
                    .applyToPast(false).build();
            var created = retentionClient.createAndGet(rule, WS_NOAPPLY_API_KEY, WS_NOAPPLY_NAME);

            assertThat(created.catchUpDone()).isTrue();
            assertThat(created.catchUpCursor()).isNull();
        }

        @Test
        @DisplayName("Small workspace: velocity estimated, catch-up deletes old data in one shot")
        void smallWorkspace_oneShotCatchUp() {
            // A fresh workspace: the catch-up is not bound to a workspace-id fraction, and the database may hold
            // other runs' rows.
            var wsId = idGenerator.generateId().toString();
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);
            Instant now = Instant.now();

            // Insert old data (18 days ago — beyond 14d retention + 3d sliding window)
            // Needs enough spans for non-zero velocity: uniq(id)/weeks >= 1
            Instant oldTime = now.minus(18, ChronoUnit.DAYS);
            UUID oldTraceId1 = idGenerator.generateId(oldTime);
            UUID oldTraceId2 = idGenerator.generateId(oldTime.plusSeconds(1));

            // Recent data (5 days ago — within retention period, should survive)
            Instant recentTime = now.minus(5, ChronoUnit.DAYS);
            UUID recentTraceId = idGenerator.generateId(recentTime);
            UUID recentSpanId = idGenerator.generateId(recentTime);

            createTestTraces(List.of(oldTraceId1, oldTraceId2, recentTraceId), API_KEY, wsName);
            var spans = new ArrayList<Span>();
            for (int i = 0; i < 5; i++) {
                spans.add(testSpan(idGenerator.generateId(oldTime.plusMillis(i)), oldTraceId1));
                spans.add(testSpan(idGenerator.generateId(oldTime.plusSeconds(1).plusMillis(i)), oldTraceId2));
            }
            spans.add(testSpan(recentSpanId, recentTraceId));
            spanClient.batchCreateSpans(spans, API_KEY, wsName);

            waitForRows("traces", wsId, 3);
            waitForRows("spans", wsId, 11);
            insertAiLabels(wsId, oldTraceId1);
            insertAiLabels(wsId, recentTraceId);

            // Create rule with applyToPast=true — saved as pending estimation (no velocity/cursor yet)
            var rule = retentionClient.buildWorkspaceRule(RetentionPeriod.SHORT_14D)
                    .applyToPast(true).build();
            var created = retentionClient.createAndGet(rule, API_KEY, wsName);

            // Rule pending estimation: no velocity, no cursor, not done
            assertThat(created.catchUpDone()).isFalse();
            assertThat(created.catchUpVelocity()).isNull();
            assertThat(created.catchUpCursor()).isNull();

            // Run the estimation job's pass until it reaches this rule — populates velocity + cursor. A pass takes
            // the 10 oldest pending rules, and other tests and runs leave theirs pending, so one pass may not reach it.
            Awaitility.await()
                    .atMost(30, TimeUnit.SECONDS)
                    .pollDelay(Duration.ZERO)
                    .pollInterval(Duration.ofMillis(100))
                    .until(() -> {
                        estimationService.estimatePendingRules();
                        return retentionClient.get(created.id(), API_KEY, wsName, 200).catchUpVelocity() != null;
                    });

            // Run catch-up — small workspace should be processed in one shot
            catchUpService.executeCatchUpCycle(now).block();

            // Old data should be deleted, recent data kept
            assertThat(countRows("traces", wsId)).isEqualTo(1);
            assertThat(countRows("spans", wsId)).isEqualTo(1);
            assertThat(countRowsById("traces", recentTraceId)).isEqualTo(1);
            assertThat(countRowsById("traces", oldTraceId1)).isZero();
            assertThat(countRowsById("traces", oldTraceId2)).isZero();
            assertAiLabelRows(wsId, oldTraceId1, 0);
            assertAiLabelRows(wsId, recentTraceId, 1);

            // Catch-up should be marked done
            var updated = retentionClient.get(created.id(), API_KEY, wsName, 200);
            assertThat(updated.catchUpDone()).isTrue();
            assertThat(updated.catchUpCursor()).isNull();
        }

    }

    @Nested
    @DisplayName("ai-labels follow their traces' retention")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AiLabelsRetention {

        @Test
        @DisplayName("A retention cycle deletes the ai-labels of the traces it deletes, and keeps the rest")
        void retentionCycleDeletesAiLabelsOfDeletedTraces() {
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var wsId = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);
            retentionClient.createAndGet(retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build(),
                    API_KEY, wsName);

            Instant now = Instant.now();
            var oldTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            var recentTraceId = idGenerator.generateId(now.minus(30, ChronoUnit.DAYS));
            createTestTrace(oldTraceId, API_KEY, wsName);
            createTestTrace(recentTraceId, API_KEY, wsName);
            waitForRows("traces", wsId, 2);
            insertAiLabels(wsId, oldTraceId);
            insertAiLabels(wsId, recentTraceId);
            // The same old trace id in a workspace without a rule.
            var otherWsId = UUID.randomUUID().toString();
            insertAiLabels(otherWsId, oldTraceId);

            retentionPolicyService.executeRetentionCycle(fractionOf(wsId), now).block();

            assertThat(countRowsById("traces", oldTraceId)).isZero();
            assertAiLabelRows(wsId, oldTraceId, 0);
            assertAiLabelRows(wsId, recentTraceId, 1);
            assertAiLabelRows(otherWsId, oldTraceId, 1);
        }

        @Test
        @DisplayName("A retention cycle keeps an expired trace that an experiment links to, with its ai-labels and "
                + "topic vectors")
        void retentionCycleKeepsAiLabelsOfExperimentTraces() {
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var wsId = idGenerator.generateId().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);
            retentionClient.createAndGet(retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D).build(),
                    API_KEY, wsName);

            Instant now = Instant.now();
            var linkedTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            var oldTraceId = idGenerator.generateId(now.minus(61, ChronoUnit.DAYS));
            createTestTraces(List.of(linkedTraceId, oldTraceId), API_KEY, wsName);
            waitForRows("traces", wsId, 2);
            experimentClient.createExperimentItem(Set.of(ExperimentItem.builder()
                    .id(idGenerator.generateId())
                    .experimentId(experimentClient.create(API_KEY, wsName))
                    .datasetItemId(idGenerator.generateId())
                    .traceId(linkedTraceId)
                    .build()), API_KEY, wsName);
            insertAiLabels(wsId, linkedTraceId);
            insertAiLabels(wsId, oldTraceId);

            retentionPolicyService.executeRetentionCycle(fractionOf(wsId), now).block();

            assertThat(countRowsById("traces", linkedTraceId)).isOne();
            assertAiLabelRows(wsId, linkedTraceId, 1);
            assertAiLabelRows(wsId, oldTraceId, 0);
        }

        /**
         * applyToPast=false: each workspace deletes only from its rule's creation up to the cutoff. The API stamps a
         * rule's creation as now, so the rules are backdated in MySQL to put their floors before the cutoff.
         */
        @Test
        @DisplayName("A bounded retention cycle deletes ai-labels from each workspace's own floor up to the cutoff")
        void boundedRetentionCycleHonorsEachWorkspaceFloor(TransactionTemplate template) {
            Instant now = Instant.now();
            var cutoff = LocalDate.ofInstant(now, ZoneOffset.UTC).minusDays(RetentionPeriod.BASE_60D.getDays())
                    .atStartOfDay(ZoneOffset.UTC).toInstant();
            // One id prefix, so all three workspaces fall into the same fraction and one cycle covers them.
            var wsLowFloor = UUID.randomUUID().toString();
            var wsHighFloor = wsLowFloor.substring(0, 8) + UUID.randomUUID().toString().substring(8);
            var wsWithoutRule = wsLowFloor.substring(0, 8) + UUID.randomUUID().toString().substring(8);
            // Both floors sit inside the 3-day sliding window, so the rule's creation is what bounds each one.
            createBoundedRule(wsLowFloor, cutoff.minus(2, ChronoUnit.DAYS), template);
            createBoundedRule(wsHighFloor, cutoff.minus(1, ChronoUnit.DAYS), template);

            var deletedAboveLowFloor = idGenerator.generateId(cutoff.minus(36, ChronoUnit.HOURS));
            var keptAfterCutoff = idGenerator.generateId(cutoff.plus(1, ChronoUnit.HOURS));
            var keptBelowHighFloor = idGenerator.generateId(cutoff.minus(36, ChronoUnit.HOURS));
            var deletedAboveHighFloor = idGenerator.generateId(cutoff.minus(12, ChronoUnit.HOURS));
            var keptWithoutRule = idGenerator.generateId(cutoff.minus(12, ChronoUnit.HOURS));
            insertAiLabels(wsLowFloor, deletedAboveLowFloor);
            insertAiLabels(wsLowFloor, keptAfterCutoff);
            insertAiLabels(wsHighFloor, keptBelowHighFloor);
            insertAiLabels(wsHighFloor, deletedAboveHighFloor);
            insertAiLabels(wsWithoutRule, keptWithoutRule);

            retentionPolicyService.executeRetentionCycle(fractionOf(wsLowFloor), now).block();

            assertAiLabelRows(wsLowFloor, deletedAboveLowFloor, 0);
            assertAiLabelRows(wsLowFloor, keptAfterCutoff, 1);
            assertAiLabelRows(wsHighFloor, keptBelowHighFloor, 1);
            assertAiLabelRows(wsHighFloor, deletedAboveHighFloor, 0);
            assertAiLabelRows(wsWithoutRule, keptWithoutRule, 1);
        }

        private void createBoundedRule(String wsId, Instant createdAt, TransactionTemplate template) {
            var wsName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, wsName, wsId, USER);
            var ruleId = retentionClient.create(retentionClient.buildWorkspaceRule(RetentionPeriod.BASE_60D)
                    .applyToPast(false).build(), API_KEY, wsName);
            template.inTransaction(WRITE, handle -> handle
                    .createUpdate("UPDATE retention_rules SET created_at = :created_at WHERE id = :id")
                    .bind("created_at", createdAt)
                    .bind("id", ruleId.toString())
                    .execute());
        }
    }

    /**
     * {@code SCOUT_FIRST_DAY_WITH_DATA} against a real ClickHouse. Its only production caller is
     * {@code RetentionEstimationService.scoutFirstDataCursor}, reached solely when the full estimation query throws
     * TOO_MANY_ROWS — which the suite exercises with a mocked {@code TraceDAO}, because the row-limit profile that
     * provokes it also blocks the INSERTs the fixture needs. So the statement had no coverage, and neither thing
     * OPIK-8241 changed about it is one a mock can catch:
     *
     * <ul>
     *   <li>the projected {@code day} became {@code toDate32(...)}, which has to keep binding into the
     *   {@code LocalDate} the DAO reads it as;</li>
     *   <li>the week bounds became the {@code Date32} expression on both operands, and one that over-restricts here
     *   fails silently — it reports a later first day, moving the catch-up cursor past real data.</li>
     * </ul>
     */
    @Nested
    @DisplayName("Scout first day with data")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ScoutFirstDayWithData {

        private static final String WS_SCOUT = UUID.randomUUID().toString();
        private static final String WS_SCOUT_API_KEY = UUID.randomUUID().toString();
        private static final String WS_SCOUT_NAME = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);
        private static final String WS_SCOUT_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);

        @BeforeAll
        void setUp() {
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), WS_SCOUT_API_KEY, WS_SCOUT_NAME, WS_SCOUT,
                    WS_SCOUT_USER);
        }

        /**
         * Three traces spanning three distinct ISO weeks, so the scan is not satisfiable from a single week and both
         * bounds have something to admit. The oldest day must come back: it is the {@code ORDER BY day LIMIT 1}
         * winner, and it is the answer the caller turns into a catch-up cursor.
         */
        @Test
        @DisplayName("returns the earliest day in range, across several weeks")
        void returnsTheEarliestDayInRange(TraceDAO traceDAO) {
            var oldest = Instant.now().minus(30, ChronoUnit.DAYS);
            var ids = List.of(
                    idGenerator.generateId(oldest),
                    idGenerator.generateId(oldest.plus(10, ChronoUnit.DAYS)),
                    idGenerator.generateId(oldest.plus(20, ChronoUnit.DAYS)));
            ids.forEach(id -> createTestTrace(id, WS_SCOUT_API_KEY, WS_SCOUT_NAME));
            waitForRows("traces", WS_SCOUT, ids.size());

            var actualFirstDay = traceDAO.scoutFirstDayWithData(WS_SCOUT,
                    idGenerator.generateId(oldest.minus(1, ChronoUnit.DAYS)),
                    idGenerator.generateId(Instant.now())).block();

            assertThat(actualFirstDay).isEqualTo(oldest.truncatedTo(ChronoUnit.DAYS));
        }

        /**
         * The empty answer, which the caller distinguishes from a real day by the {@code Instant.MAX} sentinel: a
         * range below every seeded id must scout nothing rather than fall back to the earliest row in the table.
         */
        @Test
        @DisplayName("returns the no-data sentinel for a range holding nothing")
        void returnsTheSentinelForAnEmptyRange(TraceDAO traceDAO) {
            var rangeEnd = Instant.now().minus(365, ChronoUnit.DAYS);

            var actualFirstDay = traceDAO.scoutFirstDayWithData(WS_SCOUT,
                    idGenerator.generateId(rangeEnd.minus(30, ChronoUnit.DAYS)),
                    idGenerator.generateId(rangeEnd)).block();

            assertThat(actualFirstDay).isEqualTo(Instant.MAX);
        }
    }

    // -- Resource client insert helpers --

    private void createTestTrace(UUID id, String apiKey, String wsName) {
        traceClient.createTrace(Trace.builder()
                .id(id)
                .name("test-trace")
                .projectName(PROJECT_NAME)
                .startTime(Instant.now())
                .build(), apiKey, wsName);
    }

    private void createTestTraces(List<UUID> ids, String apiKey, String wsName) {
        traceClient.batchCreateTraces(ids.stream()
                .map(id -> Trace.builder()
                        .id(id)
                        .name("test-trace")
                        .projectName(PROJECT_NAME)
                        .startTime(Instant.now())
                        .build())
                .toList(), apiKey, wsName);
    }

    private void createTestSpan(UUID id, UUID traceId, String apiKey, String wsName) {
        spanClient.createSpan(testSpan(id, traceId), apiKey, wsName);
    }

    private Span testSpan(UUID id, UUID traceId) {
        return Span.builder()
                .id(id)
                .traceId(traceId)
                .name("test-span")
                .type(SpanType.general)
                .projectName(PROJECT_NAME)
                .startTime(Instant.now())
                .build();
    }

    private void insertAiLabels(String workspaceId, UUID traceId) {
        var projectId = UUID.randomUUID();
        aiLabelStatusDAO.insert(List.of(AiLabelStatus.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task("summary")
                .traceId(traceId)
                .traceCreatedAt(Instant.now())
                .taskVersion(1)
                .rendererVersion(1)
                .status(AiLabelStatus.Status.DONE)
                .retryable(false)
                .attempt(1)
                .errorCode("")
                .jobId("job")
                .compactionLevel("none")
                .build())).block();
        aiLabelsDAO.insert(List.of(AiLabel.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task("summary")
                .traceId(traceId)
                .key(AiLabel.OUTPUT_KEY)
                .taskVersion(1)
                .answerType(AiLabel.AnswerType.OUTPUT)
                .probabilities(Map.of())
                .legend(Map.of())
                .output("{}")
                .build())).block();
        topicVectorsDAO.insert(List.of(TopicVector.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task(TopicEmbedding.SUMMARY_TASK)
                .traceId(traceId)
                .traceCreatedAt(Instant.now())
                .taskVersion(1)
                .embedModel("bge-small-en-v1.5")
                .embedDimensions(2)
                .text("summary")
                .vector(new float[]{0.6f, 0.8f})
                .build())).block();
        // TopicVectorStatus is package-private to the topics domain, so the row goes in as SQL.
        templateAsync.nonTransaction(connection -> Mono.from(connection.createStatement("""
                INSERT INTO topic_vector_status (workspace_id, project_id, task, trace_id, trace_created_at,
                    task_version, reason)
                VALUES (:workspace_id, :project_id, :task, :trace_id, now64(6), 1, 'invalid_vector')
                """)
                .bind("workspace_id", workspaceId)
                .bind("project_id", projectId.toString())
                .bind("task", TopicEmbedding.SUMMARY_TASK)
                .bind("trace_id", traceId.toString())
                .execute())
                .flatMap(result -> Mono.from(result.getRowsUpdated())))
                .block();
        traceTopicsDAO.insert(List.of(TraceTopic.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .traceId(traceId)
                .traceCreatedAt(Instant.now())
                .topicId(TraceTopic.OTHER)
                .source(TraceTopic.Source.RUN)
                .runId(idGenerator.generateId())
                .build())).block();
        judgeScoreVersionDAO.insert(JudgeAnswer.builder()
                .workspaceId(workspaceId)
                .userName("user")
                .projectId(projectId)
                .ruleId(UUID.randomUUID())
                .ruleVersion(1)
                .entityType(EntityType.TRACE)
                .entityId(traceId)
                .traceId(traceId)
                .scores(List.of(FeedbackScoreBatchItem.builder().name("score").value(BigDecimal.ONE).build()))
                .build()).block();
    }

    private void assertAiLabelRows(String workspaceId, UUID traceId, long expected) {
        for (var table : List.of("ai_labels", "ai_label_status", "topic_vectors", "topic_vector_status",
                "trace_topics", "judge_score_versions")) {
            var actual = templateAsync.nonTransaction(connection -> Mono
                    .from(connection.createStatement(
                            "SELECT count() AS cnt FROM %s WHERE workspace_id = :workspace_id AND trace_id = :trace_id"
                                    .formatted(table))
                            .bind("workspace_id", workspaceId)
                            .bind("trace_id", traceId.toString())
                            .execute())
                    .flatMap(result -> Mono.from(result.map((row, _) -> row.get("cnt", Long.class)))))
                    .block();
            assertThat(actual).as("rows in %s for trace %s", table, traceId).isEqualTo(expected);
        }
    }

    /**
     * The workspace-id fraction a retention cycle processes the workspace in, of the 48 the test config sets as
     * retention.executionsPerDay. The last fraction also takes the top of the id space, so the index is clamped to it.
     */
    private static int fractionOf(String workspaceId) {
        return Math.min((int) (Long.parseLong(workspaceId.substring(0, 8), 16) / ((0xFFFFFFFFL + 1) / 48)), 47);
    }

    // -- ClickHouse read helpers for verification --

    private long countRows(String table, String wsId) {
        return templateAsync.nonTransaction(connection -> {
            var sql = "SELECT count() as cnt FROM %s WHERE workspace_id = '%s'".formatted(table, wsId);
            return Mono.from(connection.createStatement(sql).execute())
                    .flatMap(result -> Mono.from(result.map((row, _) -> row.get("cnt", Long.class))));
        }).block();
    }

    private long countRowsById(String table, UUID id) {
        return templateAsync.nonTransaction(connection -> {
            var sql = "SELECT count() as cnt FROM %s WHERE id = '%s'".formatted(table, id);
            return Mono.from(connection.createStatement(sql).execute())
                    .flatMap(result -> Mono.from(result.map((row, _) -> row.get("cnt", Long.class))));
        }).block();
    }

    /**
     * Wait for ClickHouse to have at least {@code expected} rows for the given table/workspace.
     * Trace and span writes go through an async pipeline (Redis streams -> ClickHouse),
     * so data may not be visible immediately after REST API returns 201.
     */
    private void waitForRows(String table, String wsId, long expected) {
        Awaitility.await()
                .atMost(10, TimeUnit.SECONDS)
                .pollDelay(Duration.ZERO)
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(countRows(table, wsId))
                        .as("Expected %d rows in %s for workspace %s", expected, table, wsId)
                        .isEqualTo(expected));
    }

}
