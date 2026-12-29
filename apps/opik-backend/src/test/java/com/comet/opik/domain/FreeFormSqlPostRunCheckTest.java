package com.comet.opik.domain;

import com.clickhouse.client.api.Client;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import com.comet.opik.db.FreeFormSqlTestData;
import com.comet.opik.db.FreeFormSqlTopology;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.DatabaseAnalyticsReadOnlyFreeFormSqlConfig;
import com.comet.opik.infrastructure.FreeFormSqlPostRunCheckConfig;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.BeforeParameterizedClassInvocation;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;

/**
 * The post-run policy check end to end: the real service, the real read-only accounts (users.xml) and the real
 * query log and plans of ClickHouse, over data written through the public API ({@link FreeFormSqlTestData}), on each
 * {@link FreeFormSqlTopology}. Re-run on every ClickHouse upgrade: the check depends on what query_log and EXPLAIN
 * record.
 */
@ParameterizedClass(name = "{0}")
@EnumSource(FreeFormSqlTopology.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
@DisplayName("Free-form SQL post-run policy check, end to end")
class FreeFormSqlPostRunCheckTest {

    private static final DatabaseAnalyticsReadOnlyFreeFormSqlConfig STANDARD = TestConfigUtils.loadConfigTest()
            .getDatabaseAnalyticsReadOnlyFreeFormSql();
    private static final DatabaseAnalyticsReadOnlyFreeFormSqlConfig EXTENDED = TestConfigUtils.loadConfigTest()
            .getDatabaseAnalyticsReadOnlyFreeFormExtendedSql();
    private static final DatabaseAnalyticsReadOnlyFreeFormSqlConfig COST_INTELLIGENCE = TestConfigUtils
            .loadConfigTest().getDatabaseAnalyticsReadOnlyCostIntelligenceSql();
    /** A SQL-created account whose authored_feedback_scores policy, and local-table policies, were never created. */
    private static final String PARTIAL_USER = "ro_partial_policies";
    private static final int ROWS = FreeFormSqlTestData.PER_PROJECT;

    // ClickHouse not reused: the run starts from a freshly migrated, empty database, and the Distributed wrap cannot be
    // undone, so it must not reach a container another suite shares.
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);
        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(mysql.getJdbcUrl())
                        .databaseAnalyticsFactory(
                                ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME))
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(redis.getRedisURI())
                        .build());
    }

    @Parameter
    FreeFormSqlTopology topology;

    private ClientSupport client;
    private Client admin;
    private Client standard;
    private Client extended;
    private Client costIntelligence;
    private Client partial;
    /** The scope every case runs in: workspace A, project A1. */
    private String workspaceA;
    private UUID projectA;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        ClientSupportUtils.config(client);
        this.client = client;
        admin = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME).buildClient();
        String policy = "workspace_id = getSetting('SQL_workspace_id') AND project_id = getSetting('SQL_project_id')";
        admin.queryAll("CREATE USER %s IDENTIFIED BY '%s' SETTINGS PROFILE 'comet_llm_readonly_freeform_sql_profile'"
                .formatted(PARTIAL_USER, STANDARD.getPassword()));
        for (String table : List.of("traces", "traces_local", "spans", "spans_local", "authored_feedback_scores")) {
            if (!table.endsWith("_local") && !table.equals("authored_feedback_scores")) {
                admin.queryAll("CREATE ROW POLICY %s_partial ON %s.%s FOR SELECT USING %s AS RESTRICTIVE TO %s"
                        .formatted(table, DATABASE_NAME, table, policy, PARTIAL_USER));
            }
            admin.queryAll("GRANT SELECT ON %s.%s TO %s".formatted(DATABASE_NAME, table, PARTIAL_USER));
        }
        standard = client(STANDARD.getUsername());
        extended = client(EXTENDED.getUsername());
        costIntelligence = client(COST_INTELLIGENCE.getUsername());
        partial = client(PARTIAL_USER);
    }

    /**
     * One instance serves every topology, in {@link FreeFormSqlTopology} order: the cases run on the migrated schema,
     * then the tables are wrapped as Distributed and the cases run again on data seeded after the wrap. The wrap
     * cannot be undone, so the migrated topology must come first.
     */
    @BeforeParameterizedClassInvocation
    void applyTopology() {
        topology.apply(admin);
        var data = FreeFormSqlTestData.seed(client, wireMock, admin);
        workspaceA = data.a1().workspace().id();
        projectA = data.a1().id();
        seedSkillFlags();
    }

    /** One flag per trace, in the trace's own project. Written here because only cost-api writes this table. */
    private void seedSkillFlags() {
        admin.queryAll("""
                INSERT INTO %1$s.cipx_session_skill_flags
                    (workspace_id, project_id, skill, flag, session_id, turn, trace_id, pass_version)
                SELECT DISTINCT workspace_id, project_id, 'skill', 'workaround', toString(id), 1, id, 1
                FROM %1$s.traces WHERE workspace_id = '%2$s'
                """.formatted(DATABASE_NAME, workspaceA));
    }

    @AfterAll
    void tearDownAll() throws Exception {
        // Each release runs even if an earlier one throws, so a failed close never leaks the containers.
        try (network;
                var zk = zookeeper;
                var ch = clickHouse;
                var a = admin;
                var s = standard;
                var e = extended;
                var c = costIntelligence;
                var p = partial) {
            // WireMock is this suite's own; Redis and MySQL are the shared reusable containers, left for the rest.
            wireMock.server().stop();
        }
    }

    private Client client(String user) {
        var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME);
        factory.setUsername(user);
        factory.setPassword(STANDARD.getPassword());
        return factory.buildClient();
    }

    /** The service on real clients; {@code standardClient} and {@code standardUser} pick the standard account. */
    private FreeFormSqlQueryService service(Client standardClient, String standardUser) {
        var analytics = new DatabaseAnalyticsFactory();
        analytics.setDatabaseName(DATABASE_NAME);
        var standardConfig = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();
        standardConfig.setUsername(standardUser);
        var extendedConfig = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();
        extendedConfig.setUsername(EXTENDED.getUsername());
        var costIntelligenceConfig = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();
        costIntelligenceConfig.setUsername(COST_INTELLIGENCE.getUsername());
        var dao = flushingDao(standardClient);
        var postRunCheck = FreeFormSqlQueryServiceTest.postRunCheck(FreeFormSqlPostRunCheckConfig.Mode.ENFORCE);
        // Names are presentation, out of scope here: the enricher hands the extended account's rows back as they are.
        return new FreeFormSqlQueryService(dao, mock(FreeFormSqlEntityNameEnricher.class,
                invocation -> invocation.getArgument(0)), new FreeFormSqlQueryLogReader(dao, postRunCheck),
                postRunCheck, analytics, standardConfig, extendedConfig, costIntelligenceConfig);
    }

    /**
     * The DAO the application uses, except that each log read first flushes the log as admin in place of waiting for
     * ClickHouse's own flush interval, so a case takes milliseconds rather than the configured delay.
     */
    private FreeFormSqlQueryDAO flushingDao(Client standardClient) {
        return new FreeFormSqlQueryDAOImpl(standardClient, extended, costIntelligence, admin) {
            @Override
            public CompletableFuture<List<FreeFormSqlQueryLogEntry>> fetchQueryLog(String queryId, String user) {
                admin.queryAll("SYSTEM FLUSH LOGS ON CLUSTER '{cluster}' query_log");
                return super.fetchQueryLog(queryId, user);
            }
        };
    }

    private static String count(String from) {
        return "SELECT toJSONString(map('n', toString(count()))) AS result FROM %s".formatted(from);
    }

    private String run(String query) {
        return run(FreeFormSqlAccount.STANDARD, query);
    }

    /** Runs {@code query} as {@code account} in workspace A and project A1, through the check in enforce mode. */
    private String run(FreeFormSqlAccount account, String query) {
        return service(standard, STANDARD.getUsername())
                .executeQuery(account, workspaceA, projectA, query)
                .join().results().getFirst().get("n").asText();
    }

    static Stream<Arguments> verifiedShapes() {
        return verifiedShapes("authored_feedback_scores", "entity_id");
    }

    /** @param table one that is never Distributed and holds a row per trace, whose id is in {@code traceId} */
    private static Stream<Arguments> verifiedShapes(String table, String traceId) {
        return Stream.of(
                arguments("top-level read", count("traces"), ROWS),
                arguments("JOIN", count("traces AS t INNER JOIN traces AS u ON t.id = u.id"), ROWS),
                arguments("CTE", "WITH c AS (SELECT id FROM traces) %s".formatted(count("c")), ROWS),
                arguments("CTE over a table that is never Distributed",
                        "WITH c AS (SELECT %s FROM %s) %s".formatted(traceId, table, count("c")), ROWS),
                arguments("derived table", count("(SELECT id FROM spans)"), ROWS),
                arguments("UNION", count("(SELECT id FROM traces UNION ALL SELECT id FROM spans)"), 2 * ROWS),
                arguments("IN subquery", count("traces WHERE id IN (SELECT id FROM traces)"), ROWS),
                arguments("IN over a table read nowhere else",
                        count("spans WHERE trace_id IN (SELECT id FROM traces)"), ROWS),
                arguments("IN over a table that is never Distributed",
                        count("traces WHERE id IN (SELECT %s FROM %s)".formatted(traceId, table)), ROWS),
                arguments("EXISTS", count("traces WHERE EXISTS (SELECT 1 FROM %s)".formatted(table)), ROWS));
    }

    /** Every shape as each account, on its own client, checked as its own user and over tables it may read. */
    static Stream<Arguments> verifiedShapesAsEachAccount() {
        return Stream.of(FreeFormSqlAccount.values())
                .flatMap(account -> (switch (account) {
                    case STANDARD, EXTENDED -> verifiedShapes();
                    case COST_INTELLIGENCE -> verifiedShapes("cipx_session_skill_flags", "trace_id");
                }).map(shape -> arguments(shape.get()[0], account, shape.get()[1], shape.get()[2])));
    }

    @ParameterizedTest(name = "{0} as {1}")
    @MethodSource("verifiedShapesAsEachAccount")
    @DisplayName("results of every verifiable shape are returned, and scoped, as each account")
    void verifiedShapes(String name, FreeFormSqlAccount account, String query, int expected) {
        assertThat(run(account, query)).isEqualTo(String.valueOf(expected));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("verifiedShapes")
    @DisplayName("with no project, the extended account's results cover every project of the workspace and are verified")
    void verifiedShapesOverEveryProject(String name, String query, int expectedPerProject) {
        // Workspace A holds projects A1 and A2, so every shape counts twice what one project does.
        assertThat(service(standard, STANDARD.getUsername())
                .executeQuery(FreeFormSqlAccount.EXTENDED, workspaceA, null, query)
                .join().results().getFirst().get("n").asText()).isEqualTo(String.valueOf(2 * expectedPerProject));
    }

    static Stream<Arguments> scalarSubqueryReadingATableIsRejected() {
        return Stream.of(
                arguments("a table", """
                        SELECT toJSONString(map('n', toString((SELECT count() FROM authored_feedback_scores))))
                        AS result
                        """),
                arguments("a Distributed table", """
                        SELECT toJSONString(map('n', toString((SELECT count() FROM traces)))) AS result
                        """),
                arguments("a CTE over a table", """
                        WITH c AS (SELECT id FROM spans)
                        SELECT toJSONString(map('n', toString((SELECT count() FROM c)))) AS result
                        """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("a scalar subquery reading a table is rejected before running, with the rewrite to apply")
    void scalarSubqueryReadingATableIsRejected(String name, String query) {
        assertRejected(query, BadRequestException.class, "cannot read a table", "WITH s AS");
    }

    @Test
    @DisplayName("a scalar subquery reading no table stays allowed")
    void scalarSubqueryReadingNoTableIsAllowed() {
        assertThat(run("SELECT toJSONString(map('n', toString((SELECT 1)))) AS result")).isEqualTo("1");
    }

    @Test
    @DisplayName("a table read without its row policy is withheld, not returned")
    void missingPolicyIsWithheld() {
        assertThatThrownBy(() -> service(partial, PARTIAL_USER).executeQuery(FreeFormSqlAccount.STANDARD, workspaceA,
                projectA, count("authored_feedback_scores")).join())
                .isInstanceOf(CompletionException.class)
                .cause().satisfies(FreeFormSqlQueryServiceTest.withheld(500));
    }

    @Test
    @DisplayName("Distributed: the shard-side read of traces_local without its policy is withheld, the original gap")
    void missingLocalPolicyIsWithheld() {
        assumeTrue(topology == FreeFormSqlTopology.DISTRIBUTED, "only Distributed reads traces_local");
        assertThatThrownBy(() -> partialService().executeQuery(FreeFormSqlAccount.STANDARD, workspaceA, projectA,
                "SELECT toJSONString(map('n', toString(count()))) AS result FROM traces").join())
                .isInstanceOf(CompletionException.class)
                .cause().satisfies(FreeFormSqlQueryServiceTest.withheld(500));
    }

    /** The log entries of {@code query} run in workspace A and project A1, straight through the DAO. */
    private List<FreeFormSqlQueryLogEntry> logEntriesOf(String query) {
        var dao = flushingDao(standard);
        String queryId = UUID.randomUUID().toString();
        dao.execute(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query, queryId).join();
        return dao.fetchQueryLog(queryId, STANDARD.getUsername()).join();
    }

    @Test
    @DisplayName("every log entry of a query, shard-side ones included, records the scope it was sent with")
    void logEntriesRecordTheScope() {
        var entries = logEntriesOf(count("traces"));

        assertThat(entries).isNotEmpty().allSatisfy(entry -> {
            assertThat(entry.workspaceId()).isEqualTo(workspaceA);
            assertThat(entry.projectId()).isEqualTo(projectA.toString());
        });
        assertThat(FreeFormSqlPolicyCheck.scopeMismatch(workspaceA, projectA.toString(), entries)).isEmpty();
    }

    static Stream<Arguments> overriddenScopeIsAMismatch() {
        String otherWorkspace = UUID.randomUUID().toString();
        return Stream.of(
                arguments("workspace", "SQL_workspace_id = '%s'".formatted(otherWorkspace), otherWorkspace, null),
                arguments("project", "SQL_project_id = '*'", null, FreeFormSqlQueryDAO.PROJECT_ID_ALL));
    }

    /**
     * The service rejects a SETTINGS clause before running, so the override is run through the DAO: what the check
     * must catch if that guard is ever bypassed.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("a query overriding its scope is logged with the scope it ran with, which the check reports")
    void overriddenScopeIsAMismatch(String name, String setting, String ranWorkspace, String ranProject) {
        var entries = logEntriesOf("%s SETTINGS %s".formatted(count("traces"), setting));

        assertThat(entries).isNotEmpty().allSatisfy(entry -> {
            assertThat(entry.workspaceId()).isEqualTo(ranWorkspace == null ? workspaceA : ranWorkspace);
            assertThat(entry.projectId()).isEqualTo(ranProject == null ? projectA.toString() : ranProject);
        });
        assertThat(FreeFormSqlPolicyCheck.scopeMismatch(workspaceA, projectA.toString(), entries)).isPresent();
    }

    static Stream<Arguments> scopedSettingsAreInTheResolvedTree() {
        String traces = "SELECT id FROM traces SETTINGS SQL_workspace_id = '%s'".formatted(UUID.randomUUID());
        return Stream.of(
                arguments("the query", "SELECT count() FROM traces SETTINGS SQL_project_id = '*'"),
                arguments("derived table", "SELECT count() FROM (%s)".formatted(traces)),
                arguments("CTE", "WITH c AS (%s) SELECT count() FROM c".formatted(traces)),
                arguments("one UNION branch",
                        "SELECT count() FROM (SELECT id FROM traces UNION ALL %s)".formatted(traces)),
                arguments("JOIN",
                        "SELECT count() FROM spans AS s INNER JOIN (%s) AS t ON s.trace_id = t.id".formatted(traces)),
                arguments("IN", "SELECT count() FROM spans WHERE trace_id IN (%s)".formatted(traces)),
                arguments("EXISTS", "SELECT count() FROM spans WHERE EXISTS (%s)".formatted(traces)),
                arguments("scalar subquery", "SELECT (SELECT count() FROM (%s))".formatted(traces)));
    }

    /** Read through the DAO: the service rejects a SETTINGS clause on the AST before it resolves the tree. */
    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("ClickHouse's real resolved tree shows a setting changed by the query or by any subquery")
    void scopedSettingsAreInTheResolvedTree(String name, String query) {
        var tree = new FreeFormSqlQueryDAOImpl(standard, extended, costIntelligence, admin)
                .explainQueryTree(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query).join();

        assertThat(FreeFormSqlQueryService.containsScopedSettings(tree)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("verifiedShapes")
    @DisplayName("the resolved tree of a query that changes no setting shows none, though the scope is sent as settings")
    void resolvedTreeShowsNoSettingsOfTheRequest(String name, String query, int expected) {
        var tree = new FreeFormSqlQueryDAOImpl(standard, extended, costIntelligence, admin)
                .explainQueryTree(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query).join();

        assertThat(FreeFormSqlQueryService.containsScopedSettings(tree)).isFalse();
    }

    @Test
    @DisplayName("a setting scoped to a subquery is absent from the log, which is why the tree is checked")
    void subqueryScopedSettingIsNotInTheLog() {
        var entries = logEntriesOf(count("(SELECT id FROM traces SETTINGS SQL_workspace_id = '%s')"
                .formatted(UUID.randomUUID())));

        assertThat(FreeFormSqlPolicyCheck.scopeMismatch(workspaceA, projectA.toString(), entries)).isEmpty();
    }

    void assertRejected(String query, Class<? extends WebApplicationException> type, String... message) {
        assertThatThrownBy(() -> run(query))
                .isInstanceOf(CompletionException.class)
                .cause().isInstanceOf(type)
                .satisfies(error -> assertThat(String.valueOf(((WebApplicationException) error).getResponse()
                        .getEntity())).contains(message));
    }

    FreeFormSqlQueryService partialService() {
        return service(partial, PARTIAL_USER);
    }

    static Stream<Arguments> scalarReads() {
        String traces = "%s.traces".formatted(DATABASE_NAME);
        String spans = "%s.spans".formatted(DATABASE_NAME);
        return Stream.of(
                arguments("top-level, JOIN, derived, UNION", """
                        SELECT count() FROM traces AS t INNER JOIN (SELECT id FROM traces) AS u ON t.id = u.id,
                            (SELECT id FROM spans UNION ALL SELECT id FROM traces) AS w
                        """, Set.of()),
                arguments("CTE", "WITH c AS (SELECT id FROM spans) SELECT count() FROM c", Set.of()),
                arguments("IN and EXISTS", """
                        SELECT count() FROM traces WHERE id IN (SELECT id FROM spans)
                            AND EXISTS (SELECT 1 FROM authored_feedback_scores)
                        """, Set.of()),
                arguments("scalar with no table", "SELECT (SELECT 1)", Set.of()),
                arguments("scalar", "SELECT (SELECT count() FROM traces)", Set.of(traces)),
                arguments("scalar over a CTE resolves to its table",
                        "WITH c AS (SELECT id FROM spans) SELECT (SELECT count() FROM c)", Set.of(spans)),
                arguments("scalar nested inside IN", """
                        SELECT count() FROM traces
                        WHERE id IN (SELECT id FROM traces WHERE id != (SELECT max(id) FROM spans))
                        """, Set.of(spans)),
                arguments("scalar nested inside EXISTS", """
                        SELECT count() FROM traces
                        WHERE EXISTS (SELECT 1 FROM traces WHERE id = (SELECT min(id) FROM spans))
                        """, Set.of(spans)),
                arguments("scalar as a function argument",
                        "SELECT count() FROM traces WHERE id != (SELECT max(id) FROM spans)", Set.of(spans)));
    }

    @Test
    @DisplayName("a scalar subquery stored by reference hides its reads, so it is rejected too")
    void storedScalarIsOpaque() {
        String query = "SELECT count() FROM traces WHERE has((SELECT groupArray(id) FROM spans), id)";
        var tree = new FreeFormSqlQueryDAOImpl(standard, extended, costIntelligence, admin)
                .explainQueryTree(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query).join();
        assertThat(FreeFormSqlSubqueries.subqueryReads(tree, DATABASE_NAME).opaque()).isTrue();
        assertRejected("""
                SELECT toJSONString(map('n', toString(count()))) AS result FROM traces
                WHERE has((SELECT groupArray(id) FROM spans), id)
                """, BadRequestException.class, "cannot read a table", "too large to inspect");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("the scalar gate classifies subqueries from ClickHouse's real resolved query tree")
    void scalarReads(String name, String query, Set<String> expected) {
        var tree = new FreeFormSqlQueryDAOImpl(standard, extended, costIntelligence, admin)
                .explainQueryTree(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query).join();
        assertThat(FreeFormSqlSubqueries.subqueryReads(tree, DATABASE_NAME).scalar()).isEqualTo(expected);
    }

    @Test
    @DisplayName("reads under IN and EXISTS are named as filter reads, and a scalar nested inside one as scalar")
    void filterReads() {
        String query = """
                SELECT count() FROM traces
                WHERE id IN (SELECT id FROM spans) AND EXISTS (SELECT 1 FROM authored_feedback_scores)
                    AND id IN (SELECT id FROM traces WHERE id != (SELECT max(id) FROM spans))
                """;
        var tree = new FreeFormSqlQueryDAOImpl(standard, extended, costIntelligence, admin)
                .explainQueryTree(FreeFormSqlAccount.STANDARD, workspaceA, projectA.toString(), query).join();
        var reads = FreeFormSqlSubqueries.subqueryReads(tree, DATABASE_NAME);
        assertThat(reads.filter()).containsExactlyInAnyOrder("%s.spans".formatted(DATABASE_NAME),
                "%s.authored_feedback_scores".formatted(DATABASE_NAME), "%s.traces".formatted(DATABASE_NAME));
        assertThat(reads.scalar()).containsExactly("%s.spans".formatted(DATABASE_NAME));
    }
}
