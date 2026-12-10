package com.comet.opik.domain.topics;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.domain.ailabels.AiLabelWorkspaceDAO;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.podam.PodamFactoryUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.dropwizard.jobs.Job;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.slf4j.LoggerFactory;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The workspace, project and run helpers that the topics run tests on a running app share: opting workspaces in,
 * the runs by hand through the internal endpoint, the projects API, the discovery job fire and the waits on a
 * project's row.
 */
public final class TopicsRunsTestSupport {

    public static final Duration WAIT = Duration.ofSeconds(90);
    /** The discovery job's plan lock: a fire plans only once it takes it, and the startup fire holds it. */
    private static final LockService.Lock PLAN_LOCK = new LockService.Lock("topics:discovery:plan");
    private static final String RUNS_IN_FLIGHT = """
            SELECT CONCAT_WS(' ', workspace_id, project_id, run_id, run_mode, run_status, run_queued_at)
            FROM topic_projects WHERE run_status IN (<inFlight>)
            """;
    private static final String WORKSPACES_RUNS_IN_FLIGHT = """
            SELECT COUNT(*) FROM topic_projects
            WHERE workspace_id IN (<workspaceIds>)
            AND (run_status IN (<inFlight>)
                OR (run_mode IN (<listModes>) AND run_status = :saved AND list_run_id = run_id
                    AND labels_complete = FALSE AND run_finished_at > :savedAfter))
            """;
    /** The statuses of a run in flight, as {@link TopicProject.RunStatus#inFlight()} defines them. */
    private static final List<String> IN_FLIGHT = Arrays.stream(TopicProject.RunStatus.values())
            .filter(TopicProject.RunStatus::inFlight).map(TopicProject.RunStatus::getValue).toList();
    /** The modes of a run whose save queues its list's labelling run. */
    private static final List<String> LIST_MODES = List.of(TopicProject.RunMode.DISCOVERY.getValue(),
            TopicProject.RunMode.UPDATE.getValue());
    /** Past this since its save, a saved list's labelling run is not coming: the fixtures save lists in the past. */
    private static final Duration LABELS_QUEUE_BOUND = Duration.ofSeconds(10);

    private final OpikConfiguration opikConfig;
    private final TransactionTemplate template;
    private final TopicsTestData data;
    private final ClientSupport client;
    private final String baseUrl;
    private final WireMockServer wireMock;
    private final LockService lockService;
    private final ProjectResourceClient projects;
    /** The workspaces the tests opted in since the last {@link #releaseAll}. */
    private final Set<String> optedIn = new LinkedHashSet<>();

    public TopicsRunsTestSupport(@NonNull OpikConfiguration opikConfig, @NonNull TransactionTemplate template,
            @NonNull TopicsTestData data, @NonNull ClientSupport client, @NonNull WireMockServer wireMock,
            @NonNull LockService lockService) {
        this.opikConfig = opikConfig;
        this.template = template;
        this.data = data;
        this.client = client;
        this.baseUrl = TestUtils.getBaseUrl(client);
        this.wireMock = wireMock;
        this.lockService = lockService;
        this.projects = new ProjectResourceClient(client, baseUrl, PodamFactoryUtils.newPodamFactory());
    }

    /** The planner's window end: tomorrow (UTC). */
    public static LocalDate tomorrow() {
        return LocalDate.now(ZoneOffset.UTC).plusDays(1);
    }

    public static Instant tomorrowStart() {
        return tomorrow().atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /**
     * Every run in flight, of any workspace, as its workspace, project, run, mode, status and queue time: a
     * precondition of the tests that count the free slots, which names the runs it finds.
     */
    public List<String> runsInFlight() {
        return template.inTransaction(READ_ONLY, handle -> handle.createQuery(RUNS_IN_FLIGHT)
                .bindList("inFlight", IN_FLIGHT).mapTo(String.class)
                .list());
    }

    /**
     * What a test leaves for the next one: waits until no run of the workspaces it opted in is in flight, then takes
     * them out of topics.enabledWorkspaces. A saved discovery run or nightly update queues its labelling run only after
     * its {@code trace_topics} insert, which follows the save, so a list saved by its run in the last seconds with its
     * labels not complete counts as in flight until that labelling run is queued.
     */
    public void releaseAll() {
        var released = List.copyOf(optedIn);
        optedIn.clear();
        if (released.isEmpty()) {
            return;
        }
        try {
            Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100))
                    .until(() -> template.inTransaction(READ_ONLY, handle -> handle
                            .createQuery(WORKSPACES_RUNS_IN_FLIGHT)
                            .bindList("workspaceIds", released)
                            .bindList("inFlight", IN_FLIGHT)
                            .bindList("listModes", LIST_MODES)
                            .bind("saved", TopicProject.RunStatus.SAVED.getValue())
                            .bind("savedAfter", Instant.now().minus(LABELS_QUEUE_BOUND))
                            .mapTo(Integer.class)
                            .one()) == 0);
        } finally {
            var listed = new TreeMap<>(opikConfig.getTopics().enabledWorkspaceStages());
            released.forEach(listed::remove);
            setEnabledWorkspaces(listed);
        }
    }

    /**
     * Opted in to both, and seen by the vectors tick with no backlog: one drained backfill row, of another project,
     * so the discovery run of a project with no row of its own does not wait.
     */
    public String enabledWorkspace() {
        var workspaceId = aiLabelsOnlyWorkspace();
        optIn(workspaceId, TopicsStage.ALL);
        backfill(workspaceId, TopicsTestData.newId(), true);
        return workspaceId;
    }

    /** Lists the workspace in topics.enabledWorkspaces at {@code stage}; {@link #releaseAll} takes it out. */
    public void optIn(@NonNull String workspaceId, @NonNull TopicsStage stage) {
        optedIn.add(workspaceId);
        var listed = new TreeMap<>(opikConfig.getTopics().enabledWorkspaceStages());
        listed.put(workspaceId, stage);
        setEnabledWorkspaces(listed);
    }

    /** Opted in to ai-labels only, not listed in topics.enabledWorkspaces. */
    public String aiLabelsOnlyWorkspace() {
        var workspaceId = TopicsTestData.newId().toString();
        template.inTransaction(WRITE, handle -> {
            handle.attach(AiLabelWorkspaceDAO.class).upsert(workspaceId, true,
                    RandomStringUtils.secure().nextAlphanumeric(16));
            return null;
        });
        return workspaceId;
    }

    /** The project's backfill as the vectors tick writes it, started now, and its workspace checked now. */
    public void backfill(String workspaceId, UUID projectId, boolean drained) {
        var now = Instant.now();
        template.inTransaction(WRITE, handle -> {
            handle.attach(TopicVectorBackfillDAO.class).checked(workspaceId, now);
            var dao = handle.attach(TopicProjectDAO.class);
            dao.startBackfills(List.of(TopicBackfill.builder().workspaceId(workspaceId)
                    .projectId(projectId).backfillStartedAt(now).backfillLastDoneAt(now).build()));
            if (drained) {
                dao.recordBackfills(List.of(TopicBackfillProgress.builder().workspaceId(workspaceId)
                        .projectId(projectId).drainedAt(now).build()));
            }
            return null;
        });
    }

    /** Drops the project's queued run, unpublished, that the test queued as a run in flight. */
    public void dropQueued(String workspaceId, UUID projectId) {
        var runId = data.topicProject(projectId).runId();
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class).dropQueued(workspaceId,
                projectId, runId, TopicProject.CancelReason.PROJECT_DELETED, Instant.now()));
    }

    /** Marks the labels of the project's saved list complete, as its labelling pass does. */
    public void markLabelsComplete(String workspaceId, UUID projectId) {
        var listRunId = data.topicProject(projectId).listRunId();
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class)
                .markLabelsComplete(workspaceId, projectId, listRunId,
                        RandomStringUtils.secure().nextAlphanumeric(16)));
    }

    /**
     * Frees the plan lock, then fires {@code job} until one fire plans (a fire skips while another plan holds the
     * leader lock), and waits for that plan to end: its queue writes are done when it logs its end.
     */
    public void plan(@NonNull Job job) {
        var appender = new ListAppender<ILoggingEvent>();
        var logger = (Logger) LoggerFactory.getLogger(TopicsRunPlanner.class);
        appender.start();
        logger.addAppender(appender);
        try {
            lockService.unlockUsingToken(PLAN_LOCK).block();
            Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100)).until(() -> {
                job.doJob(null);
                return List.copyOf(appender.list).stream()
                        .anyMatch(event -> event.getMessage().startsWith("Topics plan done"));
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    /** Waits until the project's discovery run is saved and returns its run id. */
    public UUID awaitSaved(UUID projectId) {
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).listRunId())
                .isNotNull());
        return data.topicProject(projectId).listRunId();
    }

    /** Waits until the project's run failed, as its pod ends it. */
    public void awaitFailed(UUID projectId) {
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).runStatus())
                .isEqualTo(TopicProject.RunStatus.FAILED));
    }

    /** The projects that have a run, in the order given. */
    public List<UUID> withRun(List<UUID> projectIds) {
        return projectIds.stream()
                .filter(projectId -> {
                    var project = data.topicProject(projectId);
                    return project != null && project.runId() != null;
                })
                .toList();
    }

    public void awaitLabelsComplete(UUID projectId) {
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).labelsComplete())
                .isTrue());
    }

    /** No run was queued for the project: it has no row, or only the vectors tick's backfill columns. */
    public void assertNoRun(UUID projectId) {
        var project = data.topicProject(projectId);
        assertThat(project == null ? null : project.runId()).isNull();
    }

    /**
     * The project's row as {@code expected}, but for its timestamps and its Other vectors. Recursive comparison, not
     * the record's {@code equals}: the server stamps every {@link Instant} with its own clock, and the run derives the
     * {@link PrototypeVectors} (float arrays, compared by reference by the record) from clustering, so the test cannot
     * build either.
     */
    public void assertProject(UUID projectId, TopicProject expected) {
        assertThat(data.topicProject(projectId)).usingRecursiveComparison()
                .ignoringFieldsOfTypes(Instant.class, PrototypeVectors.class).isEqualTo(expected);
    }

    /** The internal endpoint's run by hand of the project's discovery, for the window until {@code night}. */
    public Response runProject(String workspaceId, UUID projectId, String night, boolean ignoreBackfill) {
        return client.target("%s/v1/internal/topics/projects/%s/run".formatted(baseUrl, projectId))
                .queryParam("workspace_id", workspaceId)
                .queryParam("night", night)
                .queryParam("ignore_backfill", ignoreBackfill)
                .request(MediaType.APPLICATION_JSON_TYPE)
                .post(Entity.json(""));
    }

    /** The endpoint refused the call (409), its answer holding {@code text}. */
    public static void assertConflict(Response response, String text) {
        try (response) {
            assertThat(response.getStatus()).isEqualTo(409);
            assertThat(response.readEntity(String.class)).contains(text);
        }
    }

    /** Runs the project's discovery by hand for {@code night}'s window, through the internal endpoint; its run id. */
    public UUID runByHand(String workspaceId, UUID projectId, LocalDate night, boolean ignoreBackfill) {
        try (var response = runProject(workspaceId, projectId, night.toString(), ignoreBackfill)) {
            assertThat(response.getStatus()).isEqualTo(202);
            return UUID.fromString(response.readEntity(JsonNode.class).path("run_id").asText());
        }
    }

    /** Queues the project's nightly update for tomorrow's night through the night endpoint; its run id. */
    public UUID runNight(String workspaceId, UUID projectId) {
        try (var response = night(workspaceId, projectId, tomorrow().toString())) {
            assertThat(response.getStatus()).isEqualTo(202);
            return UUID.fromString(response.readEntity(JsonNode.class).path("run_id").asText());
        }
    }

    /** The night endpoint's call for the project's nightly update of {@code night}. */
    public Response night(String workspaceId, UUID projectId, String night) {
        return client.target("%s/v1/internal/topics/projects/%s/night".formatted(baseUrl, projectId))
                .queryParam("workspace_id", workspaceId)
                .queryParam("night", night)
                .request(MediaType.APPLICATION_JSON_TYPE)
                .post(Entity.json(""));
    }

    /** Waits until the list's labelling run saved with the labels complete: no run of the project is in flight. */
    public void awaitLabelsSaved(UUID projectId) {
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId))
                .satisfies(project -> {
                    assertThat(project.labelsComplete()).isTrue();
                    assertThat(project.runMode()).isEqualTo(TopicProject.RunMode.LABELS);
                    assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.SAVED);
                }));
    }

    /** Creates a project as a user does, through the projects API, and returns its id. */
    public UUID createProject(String workspaceId) {
        var apiKey = mockWorkspaceAuth(workspaceId);
        return projects.createProject("topics-" + TopicsTestData.newId(), apiKey, workspaceName(workspaceId));
    }

    /** Deletes the project as a user does, through the projects API; its topic_projects row goes with it. */
    public void deleteProject(String workspaceId, UUID projectId) {
        var apiKey = mockWorkspaceAuth(workspaceId);
        projects.deleteProject(projectId, apiKey, workspaceName(workspaceId));
    }

    /** Stubs the auth service to let a fresh api key act as a user of the workspace, and returns that key. */
    private String mockWorkspaceAuth(String workspaceId) {
        var apiKey = TopicsTestData.newId().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock, apiKey, workspaceName(workspaceId), workspaceId, "user");
        return apiKey;
    }

    private void setEnabledWorkspaces(Map<String, TopicsStage> stages) {
        opikConfig.getTopics().setEnabledWorkspaces(stages.entrySet().stream()
                .map(entry -> entry.getKey() + ":" + entry.getValue().configName())
                .collect(Collectors.joining(",")));
    }

    private static String workspaceName(String workspaceId) {
        return "topics-" + workspaceId;
    }
}
