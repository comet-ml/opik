package com.comet.opik.domain;

import com.clickhouse.client.api.ServerException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.DatabaseAnalyticsReadOnlyFreeFormSqlConfig;
import com.comet.opik.infrastructure.FreeFormSqlPostRunCheckConfig;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the enrichment stage the EXTENDED account adds. It runs off the ClickHouse completion thread via
 * boundedElastic, so the contract worth pinning is that the rows still arrive, and that enrichment stays
 * presentation: when it throws, the result ClickHouse already returned is kept rather than lost.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Free-form SQL query service Test")
class FreeFormSqlQueryServiceTest {

    private static final String WORKSPACE = UUID.randomUUID().toString();
    private static final String QUERY = "SELECT toJSONString(1) AS result FROM experiments";

    @Mock
    private FreeFormSqlQueryDAO dao;
    @Mock
    private FreeFormSqlEntityNameEnricher enricher;
    @Mock
    private FreeFormSqlQueryLogReader queryLogReader;

    private FreeFormSqlQueryService service;
    private List<JsonNode> chRows;

    private static final String DATABASE = "opik";
    private static final String STANDARD_USER = "comet_readonly_freeform_sql_user";
    private static final String EXTENDED_USER = "comet_readonly_freeform_extended_sql_user";

    private void givenClickHouseReturnsOneRow() {
        chRows = List.of(JsonUtils.getJsonNodeFromString("{\"dataset_id\":\"" + UUID.randomUUID() + "\"}"));
        when(dao.explainAst(any(), anyString())).thenReturn(CompletableFuture.completedFuture(List.of("SelectQuery")));
        when(dao.explainQueryTree(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(List.of("QUERY id: 0", "  JOIN TREE",
                        "    TABLE id: 1, table_name: opik.traces")));
        when(dao.explainPlan(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture("[{\"Plan\": {\"Node Type\": \"ReadFromSystemOne\"}}]"));
        when(dao.execute(any(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        FreeFormSqlResult.builder().rows(chRows).resultRows(1).readBytes(1).build()));
        // By default the query ran under its policy, as the account it ran on.
        givenQueryLog(STANDARD_USER, List.of("opik.traces"), List.of("opik.traces"));
        inMode(FreeFormSqlPostRunCheckConfig.Mode.ENFORCE);
    }

    private void inMode(FreeFormSqlPostRunCheckConfig.Mode mode) {
        var analytics = new DatabaseAnalyticsFactory();
        analytics.setDatabaseName(DATABASE);
        service = new FreeFormSqlQueryService(dao, enricher, queryLogReader,
                postRunCheck(mode), analytics, account(STANDARD_USER),
                account(EXTENDED_USER), account("cost_intelligence_user"));
    }

    private void givenPlanReadsTracesWithoutFilter() {
        when(dao.explainPlan(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        "[{\"Plan\": {\"Node Type\": \"ReadFromMergeTree\", \"Description\": \"opik.traces\"}}]"));
    }

    private void givenScalarReadOfSpans() {
        when(dao.explainQueryTree(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(List.of("QUERY id: 0", "  PROJECTION", "    LIST id: 1",
                        "      QUERY id: 2, is_subquery: 1", "        JOIN TREE",
                        "          TABLE id: 3, table_name: opik.spans")));
    }

    private void givenQueryLog(String user, List<String> tables, List<String> policies) {
        // Stubbed for the account the query runs as only; checksTheExecutedQuery pins the query id.
        doAnswer(invocation -> CompletableFuture.completedFuture(List.of(
                logEntry(user, tables, policies, executedWith(1), executedWith(2)))))
                .when(queryLogReader).entries(anyString(), eq(user));
    }

    private static FreeFormSqlQueryLogEntry logEntry(String user, List<String> tables, List<String> policies,
            String workspaceId, String projectId) {
        return FreeFormSqlQueryLogEntry.builder().initial(true).user(user).tables(tables)
                .policyCoveredTables(policies).workspaceId(workspaceId).projectId(projectId).build();
    }

    /** An argument of the query's execution: its log entry reports the scope it was executed with. */
    private String executedWith(int argument) {
        return mockingDetails(dao).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("execute"))
                .reduce((first, last) -> last).orElseThrow().getArgument(argument);
    }

    /** The query's log entry, under its policy, reports that it ran with the given scope. */
    private void givenQueryRanWith(String workspaceId, String projectId) {
        doReturn(CompletableFuture.completedFuture(List.of(logEntry(STANDARD_USER, List.of("opik.traces"),
                List.of("opik.traces"), workspaceId, projectId))))
                .when(queryLogReader).entries(anyString(), eq(STANDARD_USER));
    }

    private static DatabaseAnalyticsReadOnlyFreeFormSqlConfig account(String user) {
        var config = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();
        config.setUsername(user);
        return config;
    }

    @Test
    @DisplayName("a table function is rejected before its arguments can be resolved")
    void tableFunctionIsRejectedBeforeResolution() {
        givenClickHouseReturnsOneRow();
        when(dao.explainAst(FreeFormSqlAccount.STANDARD, QUERY)).thenReturn(CompletableFuture.completedFuture(List.of(
                "SelectQuery (children 1)", "  TableExpression (children 1)", "   Function remote (children 1)")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE)));
                });
        verify(dao, never()).explainQueryTree(any(), anyString(), anyString(), anyString());
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static Stream<Arguments> forbiddenResolvedTables() {
        return Stream.of(
                arguments("system catalog", FreeFormSqlAccount.STANDARD, "TABLE id: 1, table_name: system.tables"),
                arguments("information schema", FreeFormSqlAccount.STANDARD,
                        "TABLE id: 1, table_name: information_schema.tables"),
                arguments("other database", FreeFormSqlAccount.STANDARD, "TABLE id: 1, table_name: other.traces"),
                arguments("extended-only table", FreeFormSqlAccount.STANDARD,
                        "TABLE id: 1, table_name: opik.experiments"),
                arguments("ungranted analytics table", FreeFormSqlAccount.EXTENDED,
                        "TABLE id: 1, table_name: opik.projects"),
                arguments("physical local table", FreeFormSqlAccount.EXTENDED,
                        "TABLE id: 1, table_name: opik.traces_local"),
                arguments("missing table name", FreeFormSqlAccount.STANDARD, "TABLE id: 1, alias: hidden"),
                arguments("table function", FreeFormSqlAccount.STANDARD,
                        "TABLE_FUNCTION id: 1, table_function_name: merge"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("forbiddenResolvedTables")
    @DisplayName("resolved reads outside the account's tables are rejected in audit mode")
    void forbiddenResolvedTableIsRejected(String label, FreeFormSqlAccount account, String tableNode) {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        when(dao.explainQueryTree(account, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL, QUERY))
                .thenReturn(
                        CompletableFuture.completedFuture(List.of("QUERY id: 0", "  JOIN TREE", "    " + tableNode)));

        assertThatThrownBy(() -> service.executeQuery(account, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE)));
                });
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static Stream<Arguments> forbiddenAstNodes() {
        return Stream.of(
                arguments("forbidden function call", "Function currentUser (children 1)"),
                arguments("alias spelling of a forbidden function", "Function authUser (children 1)"),
                arguments("bare forbidden name", "Identifier currentUser"),
                arguments("bare forbidden name with an alias", "Identifier database (alias n)"),
                arguments("forbidden name as an expression alias", "Literal UInt64_1 (alias currentUser)"),
                arguments("forbidden name as a function alias", "Function count (alias USER) (children 1)"),
                arguments("forbidden name as a CTE reference", "TableIdentifier currentDatabase"),
                arguments("forbidden name as a table alias", "TableIdentifier traces (alias schema)"),
                arguments("catalog table", "TableIdentifier system.tables"),
                arguments("catalog column without FROM", "Identifier system.one.dummy"),
                arguments("information schema column", "Identifier INFORMATION_SCHEMA.TABLES.table_name"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("forbiddenAstNodes")
    @DisplayName("forbidden names and catalog references are rejected on the AST, before ClickHouse analyses the query")
    void forbiddenAstNodeIsRejectedBeforeAnalysis(String label, String node) {
        givenClickHouseReturnsOneRow();
        when(dao.explainAst(FreeFormSqlAccount.STANDARD, QUERY)).thenReturn(CompletableFuture.completedFuture(
                List.of("SelectWithUnionQuery (children 1)", "    " + node)));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE)));
                });
        verify(dao, never()).explainQueryTree(any(), anyString(), anyString(), anyString());
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a setting the resolved tree shows on the query or a subquery is rejected before execution")
    void scopedSettingsInResolvedTreeAreRejected() {
        givenClickHouseReturnsOneRow();
        when(dao.explainQueryTree(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(List.of("QUERY id: 0", "  JOIN TREE",
                        "    QUERY id: 3, alias: __table1, is_subquery: 1", "      JOIN TREE",
                        "        TABLE id: 5, table_name: opik.traces",
                        "      SETTINGS SQL_workspace_id=%s".formatted(UUID.randomUUID()))));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.SETTINGS_CLAUSE_MESSAGE)));
                });
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static Stream<Arguments> allowedAstNodes() {
        return Stream.of(
                arguments("column qualified by a table alias", "Identifier t.user"),
                arguments("name containing a forbidden name", "Identifier user_count (alias users)"),
                arguments("alias named after a function ClickHouse never calls bare",
                        "Identifier trace_id (alias tid)"),
                arguments("string literal mentioning an alias", "Literal \\'x (alias user)\\'"),
                arguments("allowed table", "TableIdentifier traces (alias t)"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("allowedAstNodes")
    @DisplayName("names that only contain, qualify or reuse a forbidden name safely pass the AST check")
    void allowedAstNodePassesToAnalysis(String label, String node) {
        givenClickHouseReturnsOneRow();
        when(dao.explainAst(FreeFormSqlAccount.STANDARD, QUERY)).thenReturn(CompletableFuture.completedFuture(
                List.of("SelectWithUnionQuery (children 1)", "    " + node)));

        service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join();

        verify(dao).explainQueryTree(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a function the AST check misses is rejected by its resolved name, as a backstop")
    void resolvedFunctionAliasIsRejected() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        when(dao.explainAst(FreeFormSqlAccount.STANDARD, QUERY))
                .thenReturn(CompletableFuture.completedFuture(List.of("Function unexpectedAlias")));
        when(dao.explainQueryTree(FreeFormSqlAccount.STANDARD, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL, QUERY))
                .thenReturn(CompletableFuture.completedFuture(List.of(
                        "QUERY id: 0", "  FUNCTION id: 1, function_name: currentUser, result_type: String")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE)));
                });
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a failed resolved-tree preflight withholds execution in audit mode")
    void resolvedTreeFailureBlocksExecution() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        when(dao.explainQueryTree(FreeFormSqlAccount.STANDARD, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL, QUERY))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("tree unavailable")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(FreeFormSqlQueryServiceTest::assertExecutionFailed);
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a FUNCTION node whose name cannot be read is rejected, so a tree format change fails closed")
    void unreadableFunctionNodeIsRejected() {
        givenClickHouseReturnsOneRow();
        when(dao.explainQueryTree(FreeFormSqlAccount.STANDARD, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL, QUERY))
                .thenReturn(CompletableFuture.completedFuture(List.of(
                        "QUERY id: 0", "  FUNCTION id: 1, alias: u, function_name: currentUser, result_type: String")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join())
                .cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE)));
                });
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static void assertExecutionFailed(Throwable error) {
        assertThat(error).isExactlyInstanceOf(ServiceUnavailableException.class);
        var response = ((WebApplicationException) error).getResponse();
        assertThat(response.getStatus()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
        assertThat(response.getEntity())
                .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.EXECUTION_FAILED_MESSAGE)));
    }

    @Test
    @DisplayName("EXTENDED results pass through enrichment")
    void extendedResultsAreEnriched() {
        givenClickHouseReturnsOneRow();
        givenQueryLog(EXTENDED_USER, List.of("opik.experiments"), List.of("opik.experiments"));
        var enriched = List.of(JsonUtils.getJsonNodeFromString("{\"dataset_name\":\"resolved\"}"));
        when(enricher.enrich(any(), anyString())).thenReturn(enriched);

        var response = service.executeQuery(FreeFormSqlAccount.EXTENDED, WORKSPACE, null, QUERY).join();

        assertThat(response.results()).isEqualTo(enriched);
        verify(enricher).enrich(chRows, WORKSPACE);
    }

    @Test
    @DisplayName("a failing enrichment keeps the rows ClickHouse returned")
    void failedEnrichmentKeepsClickHouseRows() {
        givenClickHouseReturnsOneRow();
        givenQueryLog(EXTENDED_USER, List.of("opik.experiments"), List.of("opik.experiments"));
        when(enricher.enrich(any(), anyString())).thenThrow(new IllegalStateException("MySQL unavailable"));

        var response = service.executeQuery(FreeFormSqlAccount.EXTENDED, WORKSPACE, null, QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
    }

    @Test
    @DisplayName("STANDARD results never reach the enricher")
    void standardResultsSkipEnrichment() {
        givenClickHouseReturnsOneRow();

        var response = service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
        verify(enricher, never()).enrich(any(), anyString());
    }

    @Test
    @DisplayName("results are withheld when a table was read without its row policy")
    void resultsWithheldWhenPolicyNotApplied() {
        givenClickHouseReturnsOneRow();
        givenQueryLog(STANDARD_USER, List.of("opik.traces"), List.of());
        givenPlanReadsTracesWithoutFilter();

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(withheld(500));
        verify(enricher, never()).enrich(any(), anyString());
    }

    static Stream<Arguments> otherScopes() {
        String project = UUID.randomUUID().toString();
        return Stream.of(
                arguments("another workspace", project, UUID.randomUUID().toString(), project),
                arguments("another project", project, WORKSPACE, UUID.randomUUID().toString()),
                arguments("every project", project, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL),
                arguments("no scope", project, "", ""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherScopes")
    @DisplayName("results are withheld when the query ran with another scope than the requested one")
    void resultsWithheldWhenScopeDiffers(String name, String project, String ranWorkspace, String ranProject) {
        givenClickHouseReturnsOneRow();
        givenQueryRanWith(ranWorkspace, ranProject);

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE,
                UUID.fromString(project), QUERY).join()).cause().satisfies(withheld(500));
        verify(enricher, never()).enrich(any(), anyString());
    }

    @Test
    @DisplayName("audit: a scope mismatch is reported but the results are returned")
    void auditReturnsResultsDespiteScopeMismatch() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        givenQueryRanWith(UUID.randomUUID().toString(), FreeFormSqlQueryDAO.PROJECT_ID_ALL);

        var response = service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
        verify(queryLogReader).entries(anyString(), eq(STANDARD_USER));
    }

    @Test
    @DisplayName("results are withheld when the query has no log entry as the account it ran on")
    void resultsWithheldWithoutLogEntry() {
        givenClickHouseReturnsOneRow();
        when(queryLogReader.entries(anyString(), eq(STANDARD_USER)))
                .thenReturn(CompletableFuture.completedFuture(List.of()));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(withheld(500));
    }

    @Test
    @DisplayName("results are withheld when the check itself cannot run")
    void resultsWithheldWhenCheckFails() {
        givenClickHouseReturnsOneRow();
        when(queryLogReader.entries(anyString(), eq(STANDARD_USER)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("query_log unreachable")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(withheld(503));
    }

    static Stream<Arguments> limitErrors() {
        return Stream.of(
                Arguments.of(158, FreeFormSqlQueryService.LIMIT_MESSAGE),
                Arguments.of(159, FreeFormSqlQueryService.LIMIT_MESSAGE),
                Arguments.of(241, FreeFormSqlQueryService.LIMIT_MESSAGE),
                Arguments.of(396, FreeFormSqlQueryService.LIMIT_MESSAGE),
                Arguments.of(307, FreeFormSqlQueryService.BYTES_LIMIT_MESSAGE));
    }

    @ParameterizedTest(name = "code {0}")
    @MethodSource("limitErrors")
    @DisplayName("a ClickHouse limit error is a 400 with a constant message, not a 500")
    void limitErrorIsBadRequest(int code, String message) {
        givenClickHouseReturnsOneRow();
        var projectId = UUID.randomUUID();
        var clickHouseMessage = "DB::Exception: " + RandomStringUtils.randomAlphanumeric(20);
        when(dao.execute(eq(FreeFormSqlAccount.STANDARD), eq(WORKSPACE), eq(projectId.toString()), eq(QUERY),
                anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new ServerException(code, clickHouseMessage, 500, UUID.randomUUID().toString())));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, projectId, QUERY)
                .join()).cause().satisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(BadRequestException.class);
                    assertThat(((WebApplicationException) error).getResponse().getEntity())
                            .isEqualTo(new ErrorMessage(List.of(message)));
                });
    }

    @Test
    @DisplayName("ClickHouse's concurrent-query cap is a retryable 429, not a failed query")
    void tooManySimultaneousQueriesIsRetryable() {
        givenClickHouseReturnsOneRow();
        when(dao.execute(any(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new ServerException(202, "Too many simultaneous queries for user", 500, "query-id")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(retryable());
    }

    @Test
    @DisplayName("the concurrent-query cap hit by the post-run check is a retryable 429, not a failed check")
    void tooManySimultaneousQueriesInCheckIsRetryable() {
        givenClickHouseReturnsOneRow();
        when(dao.explainPlan(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(
                        new ServerException(202, "Too many simultaneous queries for user", 500, "query-id")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(retryable());
    }

    @Test
    @DisplayName("the check reads the log of exactly the execution it follows")
    void checksTheExecutedQuery() {
        givenClickHouseReturnsOneRow();

        var projectId = UUID.randomUUID();
        service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, projectId, QUERY).join();

        verify(dao).explainAst(FreeFormSqlAccount.STANDARD, QUERY);
        verify(dao).explainQueryTree(FreeFormSqlAccount.STANDARD, WORKSPACE, projectId.toString(), QUERY);

        var queryId = ArgumentCaptor.forClass(String.class);
        verify(dao).execute(eq(FreeFormSqlAccount.STANDARD), eq(WORKSPACE), eq(projectId.toString()), eq(QUERY),
                queryId.capture());
        verify(queryLogReader).entries(queryId.getValue(), STANDARD_USER);
    }

    @ParameterizedTest
    @EnumSource(FreeFormSqlPostRunCheckConfig.Mode.class)
    @DisplayName("a scalar subquery reading a table is rejected before execution in every mode")
    void rejectsScalarReadsBeforeExecution(FreeFormSqlPostRunCheckConfig.Mode mode) {
        givenClickHouseReturnsOneRow();
        inMode(mode);
        givenScalarReadOfSpans();

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().isExactlyInstanceOf(BadRequestException.class)
                .satisfies(error -> assertThat(((WebApplicationException) error).getResponse().getEntity())
                        .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.SCALAR_SUBQUERY_MESSAGE
                                .formatted("spans")))));
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("validate runs the parse and resolve checks, with the project bound, and never executes")
    void validateChecksWithoutExecuting() {
        givenClickHouseReturnsOneRow();
        var projectId = UUID.randomUUID();

        service.validate(FreeFormSqlAccount.EXTENDED, WORKSPACE, projectId, QUERY).join();

        verify(dao).explainAst(FreeFormSqlAccount.EXTENDED, QUERY);
        verify(dao).explainQueryTree(FreeFormSqlAccount.EXTENDED, WORKSPACE, projectId.toString(), QUERY);
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
        verify(dao, never()).explainPlan(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("validate rejects what a run rejects, with the same 400 and message")
    void validateRejectsLikeRun() {
        givenClickHouseReturnsOneRow();
        givenScalarReadOfSpans();

        assertThatThrownBy(() -> service.validate(FreeFormSqlAccount.EXTENDED, WORKSPACE, null, QUERY).join())
                .cause().isExactlyInstanceOf(BadRequestException.class)
                .satisfies(error -> assertThat(((WebApplicationException) error).getResponse().getEntity())
                        .isEqualTo(new ErrorMessage(List.of(FreeFormSqlQueryService.SCALAR_SUBQUERY_MESSAGE
                                .formatted("spans")))));
        verify(dao).explainQueryTree(FreeFormSqlAccount.EXTENDED, WORKSPACE, FreeFormSqlQueryDAO.PROJECT_ID_ALL, QUERY);
    }

    @Test
    @DisplayName("the duration histogram tags runs as operation=run and save checks, accepted or rejected, as operation=save")
    void durationTaggedByOperation() {
        var reader = InMemoryMetricReader.create();
        var meterProvider = SdkMeterProvider.builder().registerMetricReader(reader).build();
        GlobalOpenTelemetry.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().setMeterProvider(meterProvider).build());
        try {
            givenClickHouseReturnsOneRow();
            // The instruments bind to the global meter when the service is built, so build it after the swap.
            inMode(FreeFormSqlPostRunCheckConfig.Mode.ENFORCE);

            service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, null, QUERY).join();
            service.validate(FreeFormSqlAccount.EXTENDED, WORKSPACE, null, QUERY).join();
            givenScalarReadOfSpans();
            assertThatThrownBy(() -> service.validate(FreeFormSqlAccount.EXTENDED, WORKSPACE, null, QUERY).join())
                    .cause().isExactlyInstanceOf(BadRequestException.class);

            assertThat(reader.collectAllMetrics().stream()
                    .filter(metric -> metric.getName()
                            .equals(FreeFormSqlQueryService.METRIC_NAMESPACE + ".duration"))
                    .flatMap(metric -> metric.getHistogramData().getPoints().stream())
                    .map(point -> List.of(point.getAttributes().get(AttributeKey.stringKey("operation")),
                            point.getAttributes().get(AttributeKey.stringKey("result")),
                            String.valueOf(point.getCount()))))
                    .containsExactlyInAnyOrder(List.of("run", "success", "1"), List.of("save", "success", "1"),
                            List.of("save", "rejected", "1"));
        } finally {
            GlobalOpenTelemetry.resetForTest();
            meterProvider.close();
        }
    }

    @Test
    @DisplayName("audit: a violation is reported but the results are returned")
    void auditReturnsResultsDespiteViolation() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        givenQueryLog(STANDARD_USER, List.of("opik.traces"), List.of());
        givenPlanReadsTracesWithoutFilter();

        var response = service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
        verify(queryLogReader).entries(anyString(), eq(STANDARD_USER));
    }

    @Test
    @DisplayName("audit: a check that cannot run never affects the request")
    void auditIgnoresCheckFailures() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        when(dao.explainPlan(any(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("thrown before any future"));

        var response = service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
    }

    @Test
    @DisplayName("audit: a query tree that cannot be explained blocks execution")
    void auditRejectsTreeFailureBeforeCheck() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        when(dao.explainQueryTree(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("query tree unavailable")));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(FreeFormSqlQueryServiceTest::assertExecutionFailed);
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
        verify(dao, never()).explainPlan(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("audit: a malformed resolved tree blocks execution")
    void auditRejectsMalformedTreeBeforeCheck() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);
        // A null line makes the parser throw on a tree ClickHouse did return.
        when(dao.explainQueryTree(any(), anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(Stream.of("QUERY id: 0", (String) null).toList()));

        assertThatThrownBy(() -> service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY)
                .join()).cause().satisfies(FreeFormSqlQueryServiceTest::assertExecutionFailed);
        verify(dao, never()).execute(any(), anyString(), anyString(), anyString(), anyString());
        verify(dao, never()).explainPlan(any(), anyString(), anyString(), anyString());
        verify(queryLogReader, never()).entries(anyString(), anyString());
    }

    @Test
    @DisplayName("off: a valid query runs without the post-run check")
    void offRunsNoCheck() {
        givenClickHouseReturnsOneRow();
        inMode(FreeFormSqlPostRunCheckConfig.Mode.OFF);

        var response = service.executeQuery(FreeFormSqlAccount.STANDARD, WORKSPACE, UUID.randomUUID(), QUERY).join();

        assertThat(response.results()).isEqualTo(chRows);
        verify(dao).explainQueryTree(any(), anyString(), anyString(), anyString());
        verify(dao, never()).explainPlan(any(), anyString(), anyString(), anyString());
        verify(queryLogReader, never()).entries(anyString(), anyString());
    }

    /** The post-run check in {@code mode}, reading the log once with no wait. */
    static FreeFormSqlPostRunCheckConfig postRunCheck(FreeFormSqlPostRunCheckConfig.Mode mode) {
        var config = new FreeFormSqlPostRunCheckConfig();
        config.setMode(mode);
        config.setLogReadDelay(io.dropwizard.util.Duration.milliseconds(0));
        config.setMaxLogReadAttempts(1);
        return config;
    }

    static java.util.function.Consumer<Throwable> retryable() {
        return error -> {
            assertThat(error).isInstanceOf(WebApplicationException.class);
            var response = ((WebApplicationException) error).getResponse();
            assertThat(response.getStatus()).isEqualTo(429);
            assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        };
    }

    /** A withheld result: the status, and the constant message, with no row and no ClickHouse detail. */
    static java.util.function.Consumer<Throwable> withheld(int status) {
        return error -> {
            assertThat(error).isInstanceOf(WebApplicationException.class);
            var response = ((WebApplicationException) error).getResponse();
            assertThat(response.getStatus()).isEqualTo(status);
            assertThat(String.valueOf(response.getEntity())).contains("Query result withheld: its scope could not be "
                    + "verified");
        };
    }
}
