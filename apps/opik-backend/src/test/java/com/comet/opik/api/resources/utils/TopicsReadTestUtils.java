package com.comet.opik.api.resources.utils;

import com.comet.opik.api.ProjectTopics;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceSummaries;
import com.comet.opik.api.TraceSummary;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.topics.PrototypeVectors;
import com.comet.opik.domain.topics.Topic;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicProject;
import com.comet.opik.domain.topics.TopicProjectDAO;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.WireMockServer;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Handle;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Callers, projects, opt-in, topics and project state for the resource tests of the topics read API and filter. */
@RequiredArgsConstructor
public class TopicsReadTestUtils {

    public static final String RESOURCE_PATH = "%s/v1/private/topics";

    private static final String USER = RandomStringUtils.secure().nextAlphanumeric(20);
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final PodamFactory PODAM = PodamFactoryUtils.newPodamFactory();

    private final @NonNull WireMockServer wireMock;
    private final @NonNull ClientSupport client;
    private final @NonNull String baseUrl;
    private final @NonNull ProjectResourceClient projectClient;
    private final @NonNull OpikConfiguration opikConfig;

    public record Caller(String apiKey, String workspaceName, String workspaceId) {
    }

    public Caller caller() {
        var caller = new Caller(RandomStringUtils.secure().nextAlphanumeric(32),
                RandomStringUtils.secure().nextAlphanumeric(20), ID_GENERATOR.generateId().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock, caller.apiKey(), caller.workspaceName(), caller.workspaceId(),
                USER);
        return caller;
    }

    public UUID project(Caller caller) {
        return projectClient.createProject(RandomStringUtils.secure().nextAlphanumeric(20), caller.apiKey(),
                caller.workspaceName());
    }

    /**
     * {@code count} SDK traces in the project, created through the API, read back for their {@code created_at}, in
     * creation order. The API sets {@code created_at} itself and takes no visibility: a test that needs a past day or
     * a hidden trace writes it with {@link PostCutoverTraces#insertTraces}.
     */
    public List<Trace> createTraces(Caller caller, UUID projectId, int count) {
        var traceClient = new TraceResourceClient(client, baseUrl);
        var projectName = projectClient.getProject(projectId, caller.apiKey(), caller.workspaceName()).name();
        var traces = IntStream.range(0, count)
                .mapToObj(i -> PODAM.manufacturePojo(Trace.class).toBuilder()
                        .id(ID_GENERATOR.generateId())
                        .projectId(null)
                        .projectName(projectName)
                        // As the SDK logs it, so the Logs filters keep it.
                        .source(Source.SDK)
                        .usage(null)
                        .feedbackScores(null)
                        .comments(null)
                        .build())
                .toList();
        traceClient.batchCreateTraces(traces, caller.apiKey(), caller.workspaceName());
        // After the cut-over the API writes through the Distributed traces table, which ships rows in the background
        // (prefer_localhost_replica = 0 in users.xml): wait until each trace reads back. Read at once, as the batch
        // ships together: once the first trace reads back, the others mostly do too.
        return traces.stream()
                .map(trace -> Awaitility.await().atMost(10, TimeUnit.SECONDS).pollDelay(Duration.ZERO)
                        .pollInterval(100, TimeUnit.MILLISECONDS)
                        .ignoreExceptions()
                        .until(() -> traceClient.getById(trace.id(), caller.workspaceName(), caller.apiKey()),
                                read -> read.createdAt() != null))
                .toList();
    }

    /**
     * Added to aiLabels.enabledWorkspaces, and to topics.enabledWorkspaces without a stage, as a Helm change would.
     */
    public void optIn(String workspaceId) {
        optIn(workspaceId, TopicsStage.ALL);
    }

    /** As {@link #optIn(String)}, listed as {@code id:stage}. The other listed workspaces keep their stage. */
    public void optIn(String workspaceId, TopicsStage stage) {
        AiLabelsTestUtils.setEnabled(opikConfig.getAiLabels(), workspaceId, true);
        var topics = opikConfig.getTopics();
        var listed = new TreeMap<>(topics.enabledWorkspaceStages());
        listed.put(workspaceId, stage);
        topics.setEnabledWorkspaces(listed.entrySet().stream()
                .map(entry -> entry.getValue() == TopicsStage.ALL
                        ? entry.getKey()
                        : entry.getKey() + ":" + entry.getValue().configName())
                .collect(Collectors.joining(",")));
    }

    public Invocation.Builder request(Caller caller, UUID projectId) {
        return client.target(RESOURCE_PATH.formatted(baseUrl))
                .queryParam("project_id", projectId)
                .request()
                .header(HttpHeaders.AUTHORIZATION, caller.apiKey())
                .header(RequestContext.WORKSPACE_HEADER, caller.workspaceName());
    }

    /** {@code traceIds} is the raw {@code trace_ids} param. */
    public Invocation.Builder summariesRequest(Caller caller, UUID projectId, String traceIds) {
        return client.target(RESOURCE_PATH.formatted(baseUrl))
                .path("trace-summaries")
                .queryParam("project_id", projectId)
                .queryParam("trace_ids", traceIds)
                .request()
                .header(HttpHeaders.AUTHORIZATION, caller.apiKey())
                .header(RequestContext.WORKSPACE_HEADER, caller.workspaceName());
    }

    public List<TraceSummary> summaries(Caller caller, UUID projectId, List<UUID> traceIds) {
        try (var response = summariesRequest(caller, projectId, JsonUtils.writeValueAsString(traceIds)).get()) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
            return response.readEntity(TraceSummaries.class).summaries();
        }
    }

    public ProjectTopics get(Caller caller, UUID projectId) {
        try (var response = request(caller, projectId).get()) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
            return response.readEntity(ProjectTopics.class);
        }
    }

    /**
     * What run {@code runId} leaves in {@code topic_projects} when it saves the project's first list at
     * {@code savedAt}, with a window up to the start of today.
     */
    public static void saveRun(Handle handle, String workspaceId, UUID projectId, UUID runId, Instant savedAt) {
        var runDAO = handle.attach(TopicProjectDAO.class);
        startRun(handle, workspaceId, projectId, runId, savedAt.minus(Duration.ofMinutes(5)));
        runDAO.saveList(workspaceId, projectId, null, runId, savedAt,
                LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC), null);
        runDAO.markSaved(workspaceId, projectId, runId, savedAt);
    }

    /**
     * Starts run {@code runId} at {@code startedAt} as the queue does: queued, then claimed by a pod. It is a nightly
     * update when the project has a list, else a discovery run.
     */
    public static void startRun(Handle handle, String workspaceId, UUID projectId, UUID runId, Instant startedAt) {
        var runDAO = handle.attach(TopicProjectDAO.class);
        runDAO.ensureRow(workspaceId, projectId);
        var listed = runDAO.findProjects(workspaceId, List.of(projectId)).getFirst().listRunId() != null;
        var mode = listed ? TopicProject.RunMode.UPDATE : TopicProject.RunMode.DISCOVERY;
        if (runDAO.queue(workspaceId, projectId, runId, mode, startedAt) != 1
                || runDAO.claim(workspaceId, projectId, runId, startedAt, startedAt.plus(Duration.ofHours(1))) != 1) {
            throw new IllegalStateException("project '%s' has a run in flight".formatted(projectId));
        }
    }

    private static float[] unit() {
        var vector = new float[TopicEmbedding.DIMENSIONS];
        vector[0] = 1;
        return vector;
    }

    public static Topic topic(String workspaceId, UUID projectId, LocalDate born) {
        return Topic.builder()
                .id(ID_GENERATOR.generateId())
                .workspaceId(workspaceId)
                .projectId(projectId)
                .name(RandomStringUtils.secure().nextAlphanumeric(10))
                .definition(RandomStringUtils.secure().nextAlphanumeric(30))
                .born(born)
                .vectors(new PrototypeVectors(List.of(unit())))
                .build();
    }
}
