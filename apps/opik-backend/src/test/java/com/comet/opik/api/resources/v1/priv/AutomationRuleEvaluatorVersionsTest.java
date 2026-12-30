package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdate;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AutomationRuleEvaluatorResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.JudgeAlignmentConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

/** No endpoint returns a judge's versions yet, so they are read from MySQL. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class AutomationRuleEvaluatorVersionsTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String OTHER_API_KEY = UUID.randomUUID().toString();
    private static final String OTHER_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(
                        ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME))
                .redisUrl(redis.getRedisURI())
                .runtimeInfo(wireMock.runtimeInfo())
                .customConfigs(List.of(new CustomConfig("serviceToggles.pythonEvaluatorEnabled", "true")))
                .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private AutomationRuleEvaluatorResourceClient evaluatorClient;
    private ProjectResourceClient projectClient;
    private TransactionTemplate mySqlTemplate;
    private JudgeAlignmentConfig judgeAlignment;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate mySqlTemplate, OpikConfiguration configuration) {
        this.judgeAlignment = configuration.getJudgeAlignment();
        judgeAlignment.setEnabledWorkspaces(Set.of(WORKSPACE_ID));
        var baseUrl = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), OTHER_API_KEY, WORKSPACE_NAME, WORKSPACE_ID, OTHER_USER);
        this.evaluatorClient = new AutomationRuleEvaluatorResourceClient(client, baseUrl);
        this.projectClient = new ProjectResourceClient(client, baseUrl, factory);
        this.mySqlTemplate = mySqlTemplate;
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private record Version(int version, JsonNode code, String createdBy) {
    }

    /** A judge and an update that saves it again unchanged. */
    private record Judge(AutomationRuleEvaluator<?, ?> evaluator, AutomationRuleEvaluatorUpdate<?, ?> sameConfig) {

        @Override
        public String toString() {
            return evaluator.getType().getType();
        }
    }

    private Stream<Judge> llmJudges() {
        return Stream.of(traceJudge(), threadJudge(), spanJudge());
    }

    private Judge traceJudge() {
        var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
        return new Judge(evaluator, factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                .code(evaluator.getCode()).build());
    }

    private Judge threadJudge() {
        var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class);
        return new Judge(evaluator, factory.manufacturePojo(AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge.class)
                .toBuilder().code(evaluator.getCode()).build());
    }

    private Judge spanJudge() {
        var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class);
        return new Judge(evaluator, factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanLlmAsJudge.class)
                .toBuilder().code(evaluator.getCode()).build());
    }

    @ParameterizedTest
    @MethodSource("llmJudges")
    void changingTheConfigSavesANewVersion(Judge judge) {
        var id = create(judge.evaluator());
        assertThat(currentVersion(id)).isEqualTo(1);
        assertThat(versions(id)).containsExactly(new Version(1, storedCode(id), USER));
        var firstCode = storedCode(id);

        update(id, newConfig(judge), OTHER_API_KEY);

        assertThat(currentVersion(id)).isEqualTo(2);
        assertThat(storedCode(id)).isNotEqualTo(firstCode);
        assertThat(versions(id)).containsExactly(
                new Version(1, firstCode, USER), new Version(2, storedCode(id), OTHER_USER));
    }

    /** The update has another name, sampling rate, filters, enabled switch and trigger scope. */
    @ParameterizedTest
    @MethodSource("llmJudges")
    void savingTheSameConfigKeepsTheVersion(Judge judge) {
        var id = create(judge.evaluator());
        var expectedVersions = versions(id);

        update(id, judge.sameConfig(), OTHER_API_KEY);

        assertThat(currentVersion(id)).isEqualTo(1);
        assertThat(versions(id)).isEqualTo(expectedVersions);
    }

    private Stream<UnaryOperator<AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode>> eachPartOfTheConfig() {
        var other = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.class);
        return Stream.of(
                code -> code.toBuilder().messages(other.messages()).build(),
                code -> code.toBuilder().variables(Map.of("other", "input.other")).build(),
                code -> code.toBuilder().schema(other.schema()).build(),
                code -> code.toBuilder().maxCostUsd(new BigDecimal("0.42")).build(),
                code -> code.toBuilder().model(code.model().toBuilder().name("other-model").build()).build(),
                code -> code.toBuilder().model(code.model().toBuilder().temperature(0.123).build()).build(),
                code -> code.toBuilder().model(code.model().toBuilder().seed(-1).build()).build(),
                code -> code.toBuilder().model(code.model().toBuilder()
                        .customParameters(JsonUtils.getJsonNodeFromString("""
                                {"top_p": 0.5}
                                """)).build()).build());
    }

    @ParameterizedTest
    @MethodSource
    void eachPartOfTheConfig(UnaryOperator<AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode> change) {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        var update = (AutomationRuleEvaluatorUpdateLlmAsJudge) judge.sameConfig();

        update(id, update.toBuilder().code(change.apply(update.getCode())).build(), API_KEY);

        assertThat(currentVersion(id)).isEqualTo(2);
    }

    /** Numbers and nulls must compare equal after a round trip through MySQL, which stores 0.9617610501920452. */
    @Test
    void savingTheSameCustomParametersKeepsTheVersion() {
        var judge = traceJudge();
        var parameters = JsonUtils.getJsonNodeFromString("""
                {
                  "b": 1.0,
                  "a": 0.9617610501920453,
                  "nested": {"max": 12345678901, "none": null, "list": [1, 2.50]}
                }
                """);
        for (var customParameters : new JsonNode[]{parameters, null}) {
            var evaluator = (AutomationRuleEvaluatorLlmAsJudge) judge.evaluator();
            var code = evaluator.getCode().toBuilder()
                    .model(evaluator.getCode().model().toBuilder().customParameters(customParameters)
                            .temperature(0.9617610501920453).seed(null)
                            .build())
                    .build();
            var id = create(evaluator.toBuilder().code(code).build());

            update(id, ((AutomationRuleEvaluatorUpdateLlmAsJudge) judge.sameConfig()).toBuilder().code(code).build(),
                    API_KEY);

            assertThat(currentVersion(id)).isEqualTo(1);
        }
    }

    /** A browser sends 1.0 back as 1. */
    @Test
    void savingAWholeNumberWithoutItsDecimalsKeepsTheVersion() {
        var judge = traceJudge();
        var evaluator = (AutomationRuleEvaluatorLlmAsJudge) judge.evaluator();
        var id = create(evaluator.toBuilder().code(withParameters(evaluator, """
                {"top_p": 1.0}
                """)).build());

        update(id, ((AutomationRuleEvaluatorUpdateLlmAsJudge) judge.sameConfig()).toBuilder()
                .code(withParameters(evaluator, """
                        {"top_p": 1}
                        """)).build(), API_KEY);

        assertThat(currentVersion(id)).isEqualTo(1);
    }

    private static AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode withParameters(
            AutomationRuleEvaluatorLlmAsJudge evaluator, String customParameters) {
        return evaluator.getCode().toBuilder()
                .model(evaluator.getCode().model().toBuilder()
                        .customParameters(JsonUtils.getJsonNodeFromString(customParameters)).build())
                .build();
    }

    /** A config stored before a field existed has no such field. */
    @Test
    void aConfigStoredWithoutTheNewestFieldsKeepsTheVersion() {
        var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
        var code = evaluator.getCode().toBuilder()
                .model(evaluator.getCode().model().toBuilder().customParameters(null).api(null)
                        .build())
                .build();
        var id = create(evaluator.toBuilder().code(code).build());
        execute("""
                UPDATE automation_rule_evaluators
                SET code = JSON_REMOVE(code, '$.maxCostUsd', '$.model.customParameters', '$.model.api')
                WHERE id = :id
                """, id);

        update(id, factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder().code(code)
                .build(), API_KEY);

        assertThat(currentVersion(id)).isEqualTo(1);
    }

    @Test
    void anUnreadableStoredConfigIsReplaced() {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        execute("""
                UPDATE automation_rule_evaluators
                SET code = JSON_SET(code, '$.messages', 'unreadable')
                WHERE id = :id
                """, id);

        update(id, judge.sameConfig(), API_KEY);

        assertThat(currentVersion(id)).isEqualTo(2);
        assertThat(versions(id).getLast().code()).isEqualTo(storedCode(id));
    }

    @Test
    void simultaneousEditsGetDifferentVersions() throws Exception {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        var edits = IntStream.range(0, 5).mapToObj(i -> newConfig(judge)).toList();

        updateAtOnce(id, edits);

        assertThat(currentVersion(id)).isEqualTo(6);
        var actualVersions = versions(id);
        assertThat(actualVersions).extracting(Version::version).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(actualVersions).extracting(Version::code).doesNotHaveDuplicates();
        assertThat(actualVersions.getLast().code()).isEqualTo(storedCode(id));
    }

    @Test
    void simultaneousSavesOfOneConfigGetOneVersion() throws Exception {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        var edit = newConfig(judge);

        updateAtOnce(id, Collections.nCopies(5, edit));

        assertThat(currentVersion(id)).isEqualTo(2);
        assertThat(versions(id)).hasSize(2);
    }

    @ParameterizedTest
    @MethodSource("llmJudges")
    void withoutJudgeAlignmentThereAreNoVersionsUntilTheFirstEditWithIt(Judge judge) {
        judgeAlignment.setEnabledWorkspaces(Set.of(UUID.randomUUID().toString()));
        UUID id;
        try {
            id = create(judge.evaluator());
            update(id, newConfig(judge), API_KEY);

            assertThat(currentVersion(id)).isEqualTo(1);
            assertThat(versions(id)).isEmpty();
        } finally {
            judgeAlignment.setEnabledWorkspaces(Set.of(WORKSPACE_ID));
        }
        var replacedCode = storedCode(id);

        update(id, newConfig(judge), OTHER_API_KEY);

        assertThat(currentVersion(id)).isEqualTo(2);
        assertThat(versions(id)).containsExactly(
                new Version(1, replacedCode, USER), new Version(2, storedCode(id), OTHER_USER));
    }

    @Test
    void aJudgeWithVersionsKeepsGettingThemWithoutJudgeAlignment() {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        var firstVersion = versions(id).getFirst();
        judgeAlignment.setEnabledWorkspaces(Set.of());
        try {
            update(id, newConfig(judge), OTHER_API_KEY);
        } finally {
            judgeAlignment.setEnabledWorkspaces(Set.of(WORKSPACE_ID));
        }

        assertThat(currentVersion(id)).isEqualTo(2);
        assertThat(versions(id)).containsExactly(firstVersion, new Version(2, storedCode(id), OTHER_USER));
    }

    @Test
    void deletingAJudgeDeletesOnlyItsVersions() {
        var judge = traceJudge();
        var id = create(judge.evaluator());
        update(id, newConfig(judge), API_KEY);
        var keptId = create(judge.evaluator());

        try (var response = evaluatorClient.delete(null, WORKSPACE_NAME, API_KEY,
                BatchDelete.builder().ids(Set.of(id)).build(), HttpStatus.SC_NO_CONTENT)) {
            assertThat(response.hasEntity()).isFalse();
        }

        assertThat(versions(id)).isEmpty();
        assertThat(versions(keptId)).hasSize(1);
    }

    private Stream<Judge> pythonEvaluators() {
        return Stream.of(
                new Judge(factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateUserDefinedMetricPython.class)),
                new Judge(factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython.class)),
                new Judge(factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython.class)));
    }

    @ParameterizedTest
    @MethodSource
    void pythonEvaluators(Judge evaluator) {
        var id = create(evaluator.evaluator());

        update(id, evaluator.sameConfig(), API_KEY);

        assertThat(currentVersion(id)).isEqualTo(1);
        assertThat(versions(id)).isEmpty();
    }

    private AutomationRuleEvaluatorUpdate<?, ?> newConfig(Judge judge) {
        return factory.manufacturePojo(judge.sameConfig().getClass());
    }

    private UUID create(AutomationRuleEvaluator<?, ?> evaluator) {
        return evaluatorClient.createEvaluator(evaluator.toBuilder().projectIds(Set.of(createProject())).build(),
                WORKSPACE_NAME, API_KEY);
    }

    private void update(UUID id, AutomationRuleEvaluatorUpdate<?, ?> update, String apiKey) {
        sendUpdate(id, withNewProject(update), apiKey);
    }

    /** Sends the updates together, their projects already created. */
    private void updateAtOnce(UUID id, List<? extends AutomationRuleEvaluatorUpdate<?, ?>> updates) throws Exception {
        var barrier = new CyclicBarrier(updates.size());
        var requests = updates.stream().map(this::withNewProject).map(update -> (Callable<Void>) () -> {
            barrier.await(10, TimeUnit.SECONDS);
            sendUpdate(id, update, API_KEY);
            return null;
        }).toList();
        try (var executor = Executors.newFixedThreadPool(updates.size())) {
            for (var request : executor.invokeAll(requests)) {
                request.get();
            }
        }
    }

    private AutomationRuleEvaluatorUpdate<?, ?> withNewProject(AutomationRuleEvaluatorUpdate<?, ?> update) {
        return update.toBuilder().projectIds(Set.of(createProject())).build();
    }

    private void sendUpdate(UUID id, AutomationRuleEvaluatorUpdate<?, ?> update, String apiKey) {
        evaluatorClient.updateEvaluator(id, WORKSPACE_NAME, update, apiKey, HttpStatus.SC_NO_CONTENT).close();
    }

    private UUID createProject() {
        return projectClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
    }

    private int currentVersion(UUID id) {
        return mySqlTemplate.inTransaction(READ_ONLY, handle -> handle
                .createQuery("SELECT version FROM automation_rule_evaluators WHERE id = :id")
                .bind("id", id.toString()).mapTo(Integer.class).one());
    }

    private JsonNode storedCode(UUID id) {
        String code = mySqlTemplate.inTransaction(READ_ONLY, handle -> handle
                .createQuery("SELECT code FROM automation_rule_evaluators WHERE id = :id")
                .bind("id", id.toString()).mapTo(String.class).one());
        return JsonUtils.getJsonNodeFromString(code);
    }

    private List<Version> versions(UUID id) {
        return new ArrayList<>(mySqlTemplate.inTransaction(READ_ONLY, handle -> handle
                .createQuery("""
                        SELECT version, code, created_by
                        FROM automation_rule_evaluator_versions
                        WHERE workspace_id = :workspaceId AND rule_id = :id
                        ORDER BY version
                        """)
                .bind("workspaceId", WORKSPACE_ID).bind("id", id.toString())
                .map((row, context) -> new Version(row.getInt("version"),
                        JsonUtils.getJsonNodeFromString(row.getString("code")), row.getString("created_by")))
                .list()));
    }

    private void execute(String sql, UUID id) {
        mySqlTemplate.inTransaction(WRITE, handle -> handle.createUpdate(sql).bind("id", id.toString()).execute());
    }
}
