package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Dataset;
import com.comet.opik.api.Optimization;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.StatsUtils;
import com.comet.opik.api.resources.utils.TestContainersSetupWithMinIO;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.OptimizationResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.podam.PodamFactoryUtils;
import com.google.inject.Injector;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Find project optimizations")
@ExtendWith(DropwizardAppExtensionProvider.class)
class OptimizationsResourceFindProjectOptimizationsTest {

    private static final String USER = UUID.randomUUID().toString();

    private static final String[] OPTIMIZATION_IGNORED_FIELDS = {"datasetId", "createdAt",
            "lastUpdatedAt", "createdBy", "lastUpdatedBy", "studioConfig", "datasetName",
            "baselineObjectiveScore", "bestObjectiveScore", "baselineDuration", "bestDuration",
            "baselineCost", "bestCost", "totalOptimizationCost", "experimentScores",
            "projectName"};

    private final TestContainersSetupWithMinIO setup = new TestContainersSetupWithMinIO();

    @RegisterApp
    private final TestDropwizardAppExtension APP = setup.APP;

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private OptimizationResourceClient optimizationResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private ProjectResourceClient projectResourceClient;
    private ConnectionFactory connectionFactory;

    @BeforeAll
    void setUpAll(ClientSupport client, Injector injector) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.optimizationResourceClient = new OptimizationResourceClient(client, baseURI, factory);
        this.datasetResourceClient = new DatasetResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, factory);
        this.connectionFactory = injector.getInstance(ConnectionFactory.class);

        ClientSupportUtils.config(client);
    }

    @AfterAll
    void tearDownAll() {
        setup.wireMock.server().stop();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(setup.wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(factory);
    }

    @Test
    @DisplayName("when getting optimizations by project, then return only that project's optimizations")
    void whenGettingOptimizationsByProjectId__thenReturnOnlyProjectOptimizations() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var optimizations = List.of(
                optimizationResourceClient.createPartialOptimization().projectName(projectName).build(),
                optimizationResourceClient.createPartialOptimization().projectName(projectName).build());
        var ids = optimizations.stream()
                .map(o -> optimizationResourceClient.create(o, apiKey, workspaceName))
                .toList();
        var expected = List.of(
                optimizations.get(0).toBuilder().id(ids.get(0)).projectId(projectId).build(),
                optimizations.get(1).toBuilder().id(ids.get(1)).projectId(projectId).build());

        var otherProjectName = "project-" + UUID.randomUUID();
        projectResourceClient.createProject(otherProjectName, apiKey, workspaceName);
        optimizationResourceClient.create(
                optimizationResourceClient.createPartialOptimization().projectName(otherProjectName).build(),
                apiKey, workspaceName);

        var page = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 10, null, null, null, 200);

        assertThat(page.total()).isEqualTo(2);
        assertOptimizationsMatch(page.content(), expected.reversed());
    }

    @Test
    @DisplayName("when filtering by name, then return only matching optimizations")
    void whenFilteringByName__thenReturnMatchingOptimizations() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var matchingName = "matching-" + UUID.randomUUID();
        var matched = optimizationResourceClient.createPartialOptimization()
                .name(matchingName).projectName(projectName).build();
        var matchedId = optimizationResourceClient.create(matched, apiKey, workspaceName);
        matched = matched.toBuilder().id(matchedId).projectId(projectId).build();

        optimizationResourceClient.create(
                optimizationResourceClient.createPartialOptimization().projectName(projectName).build(),
                apiKey, workspaceName);

        var page = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 10, null, matchingName, null, 200);

        assertThat(page.total()).isEqualTo(1);
        assertOptimizationsMatch(page.content(), List.of(matched));
    }

    /**
     * An optimization with no experiments is served by a projection that skips the aggregate pipeline, because
     * every aggregate there derives from the optimization's experiments. The defaults it substitutes must match
     * what the full pipeline yields for empty input. These fields sit in {@code OPTIMIZATION_IGNORED_FIELDS} for
     * the other tests in this class, so nothing else covers them - hence the explicit assertions.
     * {@code totalOptimizationCost} is zero rather than null because {@code sum()} over an empty group returns 0.
     */
    @Test
    @DisplayName("when an optimization has no experiments, then aggregate fields carry their empty-input values")
    void whenOptimizationHasNoExperiments__thenAggregateFieldsAreEmptyInputValues() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var created = optimizationResourceClient.createPartialOptimization().projectName(projectName).build();
        var optimizationId = optimizationResourceClient.create(created, apiKey, workspaceName);
        var expected = created.toBuilder().id(optimizationId).projectId(projectId).build();

        var page = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 10, null, null, null, 200);

        assertOptimizationsMatch(page.content(), List.of(expected));

        var optimization = page.content().getFirst();

        assertThat(optimization.numTrials()).isZero();
        // getScoresAggregation maps an empty score map to null rather than an empty list
        assertThat(optimization.feedbackScores()).isNull();
        assertThat(optimization.bestObjectiveScore()).isNull();
        assertThat(optimization.baselineObjectiveScore()).isNull();
        assertThat(optimization.bestDuration()).isNull();
        assertThat(optimization.baselineDuration()).isNull();
        assertThat(optimization.bestCost()).isNull();
        assertThat(optimization.baselineCost()).isNull();
        // sum() over an empty group is 0, not null
        StatsUtils.assertBigDecimalEquals(optimization.totalOptimizationCost(), BigDecimal.ZERO);
    }

    @Test
    @DisplayName("when project has no optimizations, then return empty page")
    void whenProjectHasNoOptimizations__thenReturnEmptyPage() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var page = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 10, null, null, null, 200);

        assertThat(page.total()).isEqualTo(0);
        assertThat(page.content()).isEmpty();
    }

    @Test
    @DisplayName("when size is 0, then return the filtered total without running the list query")
    void whenSizeIsZero__thenReturnTotalWithoutListQuery() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var matchingName = "matching-" + UUID.randomUUID();
        optimizationResourceClient.create(
                optimizationResourceClient.createPartialOptimization().name(matchingName).projectName(projectName)
                        .build(),
                apiKey, workspaceName);
        optimizationResourceClient.create(
                optimizationResourceClient.createPartialOptimization().projectName(projectName).build(),
                apiKey, workspaceName);

        var actualProjectPage = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 0, null, null, null, 200);
        var actualFilteredPage = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 0, null, matchingName, null, 200);
        var actualWorkspacePage = optimizationResourceClient.find(
                apiKey, workspaceName, 1, 0, null, null, null, 200);

        var expectedPage = new Optimization.OptimizationPage(1, 0, 2, List.of(), List.of());
        assertThat(actualProjectPage).isEqualTo(expectedPage);
        assertThat(actualFilteredPage).isEqualTo(expectedPage.toBuilder().total(1).build());
        assertThat(actualWorkspacePage).isEqualTo(expectedPage);

        // The size=1 read comes last, so once its list query is logged, one of the reads above would be too.
        optimizationResourceClient.findByProject(projectId, apiKey, workspaceName, 1, 1, null, null, null, 200);
        Awaitility.await()
                .atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(listQueryComments(workspaceId))
                        .singleElement().asString().contains("size=1"));
    }

    @Test
    @DisplayName("when filtering by datasetId, then return only optimizations with that dataset")
    void whenFilteringByDatasetId__thenReturnMatchingOptimizations() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);

        var projectName = "project-" + UUID.randomUUID();
        var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

        var dataset = buildDataset();
        datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

        var matched = optimizationResourceClient.createPartialOptimization()
                .datasetId(dataset.id()).datasetName(dataset.name()).projectName(projectName).build();
        var matchedId = optimizationResourceClient.create(matched, apiKey, workspaceName);
        matched = matched.toBuilder().id(matchedId).projectId(projectId).build();

        optimizationResourceClient.create(
                optimizationResourceClient.createPartialOptimization().projectName(projectName).build(),
                apiKey, workspaceName);

        var page = optimizationResourceClient.findByProject(
                projectId, apiKey, workspaceName, 1, 10, dataset.id(), null, null, 200);

        assertThat(page.total()).isEqualTo(1);
        assertOptimizationsMatch(page.content(), List.of(matched));
    }

    private List<String> listQueryComments(String workspaceId) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> Flux.from(connection.createStatement("SYSTEM FLUSH LOGS").execute())
                        .flatMap(Result::getRowsUpdated)
                        .thenMany(Flux.from(connection.createStatement("""
                                SELECT log_comment
                                FROM system.query_log
                                WHERE type = 'QueryFinish' AND is_initial_query
                                AND log_comment LIKE 'find_optimizations%'
                                AND position(log_comment, :workspace_id) > 0
                                """).bind("workspace_id", workspaceId).execute()))
                        .flatMap(result -> result.map((row, metadata) -> row.get("log_comment", String.class))))
                .collectList()
                .block();
    }

    /**
     * Compares returned optimizations to the expected entities. The aggregate fields in
     * {@code OPTIMIZATION_IGNORED_FIELDS} are excluded because they are computed from the optimization's
     * experiments rather than supplied on creation; assert them explicitly where they matter.
     */
    private void assertOptimizationsMatch(List<Optimization> actual, List<Optimization> expected) {
        assertThat(actual)
                .usingRecursiveComparison()
                .ignoringFields(OPTIMIZATION_IGNORED_FIELDS)
                .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                .isEqualTo(expected);
    }
}
