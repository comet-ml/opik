package com.comet.opik.domain.topics;

import com.comet.opik.api.resources.utils.TopicsReadTestUtils;
import com.comet.opik.api.resources.utils.TopicsReadTestUtils.Caller;
import com.comet.opik.domain.ailabels.AiLabelStatus;
import com.comet.opik.domain.ailabels.AiLabelStatusDAO;
import com.comet.opik.domain.ailabels.AiLabelTaskRegistry;
import com.comet.opik.domain.ailabels.AiLabelWorkspaceDAO;
import com.comet.opik.domain.ailabels.AiLabelsDAO;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.google.inject.Injector;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.RandomStringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.domain.ailabels.AiLabelTaskLoader.CLASSPATH_DIRECTORY;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.doneStatus;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.outputLabel;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

/**
 * The workspaces, projects and ai-labels output that the topic vectors tests on a running app share. Workspaces and
 * projects go through the projects API. The vectors tick reads the ai-labels output: the rows are written through
 * ai-labels' own DAOs, as its tick writes them, because producing them through the ai-labels job would need an LLM
 * answer per trace and test ai-labels instead of the vectors.
 */
@RequiredArgsConstructor
public final class TopicVectorsTestSupport {

    private static final String USER = RandomStringUtils.secure().nextAlphanumeric(20);

    private final @NonNull OpikConfiguration opikConfig;
    private final @NonNull TransactionTemplate template;
    private final @NonNull TransactionTemplateAsync templateAsync;
    private final @NonNull TopicsReadTestUtils readUtils;
    private final @NonNull AiLabelsDAO labelsDAO;
    private final @NonNull AiLabelStatusDAO statusDAO;
    private final @NonNull TopicVectorBackfillService backfillService;
    private final @NonNull TopicWorkspaceService workspaceService;

    /** The workspace's long-read retry key in Redis. */
    public static String longReadRetryKey(String workspaceId) {
        return LongReadRetry.key(workspaceId);
    }

    /**
     * A tick service as Guice builds it, on the app's beans, with its own {@code workspaces} and a writer that inserts
     * vectors through {@code writerDAO}: a new pod or leader, or one with a failing part. Its state is the app's
     * stores, never its own fields.
     */
    public static TopicVectorsTickService newTick(Injector injector, TopicWorkspaceService workspaces,
            TopicVectorsDAO writerDAO) {
        var opikConfig = injector.getInstance(OpikConfiguration.class);
        var topics = opikConfig.getTopics();
        var vectorsDAO = injector.getInstance(TopicVectorsDAO.class);
        var backfills = injector.getInstance(TopicVectorBackfillService.class);
        var metrics = injector.getInstance(TopicVectorsMetrics.class);
        var writer = new TopicVectorWriter(writerDAO, injector.getInstance(TopicEmbedder.class), metrics,
                injector.getInstance(TopicsArrivalService.class));
        return new TopicVectorsTickService(topics, opikConfig.getAiLabels(), workspaces, vectorsDAO,
                injector.getInstance(AiLabelTaskRegistry.class), writer,
                new TopicVectorDiscovery(topics, vectorsDAO, backfills, metrics),
                new TopicVectorBackfiller(topics, vectorsDAO, backfills, writer, metrics), metrics,
                injector.getInstance(LongReadRetry.class));
    }

    public TopicVectorsTables tables() {
        return new TopicVectorsTables(template, templateAsync);
    }

    public TopicsConfig.VectorsConfig config() {
        return opikConfig.getTopics().getVectors();
    }

    /** Opted in to ai-labels and listed in topics.enabledWorkspaces: the vectors tick reads it. */
    public Caller enabledWorkspace() {
        return workspaceWith(true, true);
    }

    /** Enabled in ai_label_workspaces or not, and listed in topics.enabledWorkspaces or not. */
    public Caller workspaceWith(boolean aiLabels, boolean listed) {
        var caller = readUtils.caller();
        setAiLabels(caller.workspaceId(), aiLabels);
        if (listed) {
            setListed(caller.workspaceId(), true);
        }
        return caller;
    }

    /** Takes the workspace off ai-labels, as its admin does, with no deploy. */
    public void workspaceOptOut(String workspaceId) {
        setAiLabels(workspaceId, false);
    }

    /** The workspace's ai_label_workspaces row, as its admin's opt-in or opt-out writes it. */
    private void setAiLabels(String workspaceId, boolean enabled) {
        template.inTransaction(WRITE, handle -> {
            handle.attach(AiLabelWorkspaceDAO.class).upsert(workspaceId, enabled, USER);
            return null;
        });
    }

    /** The workspace's vectors watermark, {@code null} before its first workspace read. */
    public Instant watermark(String workspaceId) {
        return workspaceService.vectorsWatermarks(List.of(workspaceId)).get(workspaceId);
    }

    /** Listed in topics.enabledWorkspaces only, with no ai_label_workspaces row at all. */
    public Caller listedWithoutAiLabelsRow() {
        var caller = readUtils.caller();
        setListed(caller.workspaceId(), true);
        return caller;
    }

    /**
     * Adds the workspace to topics.enabledWorkspaces at every stage, or removes it, as a Helm change would. The other
     * listed workspaces keep their stage.
     */
    public void setListed(String workspaceId, boolean listed) {
        var topics = opikConfig.getTopics();
        var stages = new TreeMap<>(topics.enabledWorkspaceStages());
        if (listed) {
            stages.put(workspaceId, TopicsStage.ALL);
        } else {
            stages.remove(workspaceId);
        }
        topics.setEnabledWorkspaces(stages.entrySet().stream()
                .map(entry -> "%s:%s".formatted(entry.getKey(), entry.getValue().configName()))
                .collect(Collectors.joining(",")));
    }

    /** A project created as a user does, through the projects API. */
    public UUID project(Caller caller) {
        return readUtils.project(caller);
    }

    /** {@code count} projects of the caller, created concurrently through the projects API, in no set order. */
    public List<UUID> projects(Caller caller, int count) {
        return createProjects(Collections.nCopies(count, caller)).stream().map(Map.Entry::getValue).toList();
    }

    /** One project per caller, created concurrently through the projects API, by workspace id. */
    public Map<String, UUID> projects(List<Caller> callers) {
        return createProjects(callers).stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** A project for each of {@code callers}, all created at once through the projects API, with its workspace id. */
    private List<Map.Entry<String, UUID>> createProjects(List<Caller> callers) {
        return Flux.fromIterable(callers)
                .flatMap(caller -> Mono.fromCallable(() -> Map.entry(caller.workspaceId(), project(caller)))
                        .subscribeOn(Schedulers.boundedElastic()), callers.size())
                .collectList()
                .block();
    }

    /** A new project with {@code count} traces labeled, as ai-labels writes them. */
    public List<UUID> labelTraces(Caller caller, int count, int taskVersion) {
        return labelTraces(caller.workspaceId(), project(caller), count, taskVersion);
    }

    /** {@code count} traces labeled as ai-labels writes them: the output rows, then the done statuses. */
    public List<UUID> labelTraces(String workspaceId, UUID projectId, int count, int taskVersion) {
        var traceIds = IntStream.range(0, count).mapToObj(i -> TopicsTestData.newId()).toList();
        label(workspaceId, projectId, traceIds, taskVersion);
        return traceIds;
    }

    public void label(String workspaceId, UUID projectId, List<UUID> traceIds, int taskVersion) {
        labelsDAO.insert(traceIds.stream().map(traceId -> outputLabel(workspaceId, projectId, traceId, taskVersion))
                .toList()).block();
        statusDAO.insert(traceIds.stream().map(traceId -> doneStatus(workspaceId, projectId, traceId, taskVersion))
                .toList()).block();
    }

    /** A done status with no output row, as when ai-labels' output insert failed. */
    public void statusOnly(String workspaceId, UUID projectId, UUID traceId) {
        statusDAO.insert(List.of(doneStatus(workspaceId, projectId, traceId, 1))).block();
    }

    /** The trace labeled with {@code summary}: an output row, then a done status, as ai-labels writes them. */
    public void labelWith(String workspaceId, UUID projectId, UUID traceId, String summary) {
        labelIntents(workspaceId, projectId, List.of(traceId), List.of(summary));
    }

    /** One trace per text, labeled with the text as its summary. */
    public List<UUID> labelIntents(String workspaceId, UUID projectId, List<String> texts) {
        var traceIds = texts.stream().map(text -> TopicsTestData.newId()).toList();
        labelIntents(workspaceId, projectId, traceIds, texts);
        return traceIds;
    }

    /** Trace {@code i} labeled with {@code texts[i]} as its summary. */
    public void labelIntents(String workspaceId, UUID projectId, List<UUID> traceIds, List<String> texts) {
        labelsDAO.insert(IntStream.range(0, texts.size())
                .mapToObj(i -> outputLabel(workspaceId, projectId, traceIds.get(i), 1, texts.get(i)))
                .toList()).block();
        statusDAO.insert(traceIds.stream().map(traceId -> doneStatus(workspaceId, projectId, traceId, 1)).toList())
                .block();
    }

    /**
     * {@code count} traces with output rows and done statuses written {@code daysAgo} days ago, a second apart:
     * older than the short window. The status time is set by ClickHouse on insert, so a past one is a fixture.
     */
    public List<UUID> oldStatuses(String workspaceId, UUID projectId, int count, int daysAgo) {
        var traceIds = IntStream.range(0, count).mapToObj(i -> TopicsTestData.newId()).toList();
        labelsDAO.insert(traceIds.stream().map(traceId -> outputLabel(workspaceId, projectId, traceId, 1)).toList())
                .block();
        var first = Instant.now().minus(daysAgo, ChronoUnit.DAYS);
        tables().insertStatusesAt(workspaceId, projectId, 1, IntStream.range(0, count).boxed()
                .collect(Collectors.toMap(traceIds::get, i -> first.plusSeconds(i))));
        return traceIds;
    }

    /**
     * Gives the project a drained backfill row, as a project whose backfill ended earlier has: its new traces are the
     * workspace read's, which keeps the watermark and takes one cap per tick.
     */
    public void markDrained(String workspaceId, UUID projectId) {
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        backfillService.start(List.of(TopicBackfill.builder().workspaceId(workspaceId)
                .projectId(projectId).backfillStartedAt(now).backfillLastDoneAt(now).build()));
        backfillService.record(List.of(TopicBackfillProgress.builder().workspaceId(workspaceId)
                .projectId(projectId).drainedAt(now).build()));
    }

    /** Backfill rows started now and not drained, as a discovery leaves the projects it found. */
    public void startBackfills(String workspaceId, List<UUID> projectIds) {
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        backfillService.start(projectIds.stream().map(projectId -> TopicBackfill.builder().workspaceId(workspaceId)
                .projectId(projectId).backfillStartedAt(now).backfillLastDoneAt(now).build()).toList());
    }

    /** The vectors the tick writes for traces labeled with {@code texts} as their summaries, in trace order. */
    public List<TopicVector> intentVectors(String workspaceId, UUID projectId, List<UUID> traceIds,
            List<String> texts) {
        return IntStream.range(0, traceIds.size())
                .mapToObj(i -> TopicVectorsFixtures.vector(workspaceId, projectId, traceIds.get(i), 1).toBuilder()
                        .text(texts.get(i))
                        .vector(TopicVectorsFixtures.expectedVector(texts.get(i)))
                        .build())
                .toList();
    }

    public List<TopicVector> vectors(String workspaceId, Collection<UUID> traceIds) {
        return tables().vectors(workspaceId, traceIds);
    }

    public Map<UUID, String> statuses(String workspaceId, Collection<UUID> traceIds) {
        return tables().statuses(workspaceId, traceIds);
    }

    /** The workspace's live vector rows. */
    public long countRows(String workspaceId) {
        return templateAsync.nonTransaction(connection -> Mono
                .from(connection.createStatement("""
                        SELECT count() AS cnt FROM (
                            SELECT trace_id, is_deleted FROM topic_vectors WHERE workspace_id = :workspace_id
                            ORDER BY workspace_id, project_id, trace_id, task_version, last_updated_at DESC
                            LIMIT 1 BY workspace_id, project_id, trace_id, task_version)
                        WHERE is_deleted = 0
                        """)
                        .bind("workspace_id", workspaceId)
                        .execute())
                .flatMap(result -> Mono.from(result.map((row, metadata) -> row.get("cnt", Long.class)))))
                .block();
    }

    /** The workspace's trace ids with a vector row; trace ids, not whole vectors, for reads of many traces. */
    public List<UUID> writtenTraceIds(String workspaceId) {
        return templateAsync.nonTransaction(connection -> Flux
                .from(connection.createStatement("""
                        SELECT DISTINCT trace_id FROM topic_vectors WHERE workspace_id = :workspace_id
                        """)
                        .bind("workspace_id", workspaceId)
                        .execute())
                .flatMap(result -> result.map((row, metadata) -> UUID.fromString(row.get("trace_id", String.class))))
                .collectList())
                .block();
    }

    /** Which of {@code traceIds} still have an {@code ai_label_status} row in the project, read through ai-labels. */
    public List<UUID> aiLabelStatuses(String workspaceId, UUID projectId, Collection<UUID> traceIds) {
        return statusDAO.findLatestByTraceIds(workspaceId, Set.copyOf(traceIds))
                .filter(status -> status.projectId().equals(projectId))
                .map(AiLabelStatus::traceId)
                .distinct()
                .collectList()
                .block();
    }

    /** The latest {@code trace_topics} row of each trace of the project, a run's row winning a tie. */
    public List<TraceTopic> traceTopics(String workspaceId, UUID projectId) {
        return templateAsync.nonTransaction(connection -> Flux.from(connection.createStatement("""
                SELECT trace_id, trace_created_at, topic_id, source, run_id
                FROM trace_topics
                WHERE workspace_id = :workspace_id AND project_id = :project_id
                ORDER BY trace_id, last_updated_at DESC, source = 'run' DESC
                LIMIT 1 BY trace_id
                """)
                .bind("workspace_id", workspaceId)
                .bind("project_id", projectId.toString())
                .execute())
                .flatMap(result -> result.map((row, metadata) -> TraceTopic.builder()
                        .workspaceId(workspaceId)
                        .projectId(projectId)
                        .traceId(UUID.fromString(row.get("trace_id", String.class)))
                        .traceCreatedAt(row.get("trace_created_at", Instant.class))
                        .topicId(UUID.fromString(row.get("topic_id", String.class)))
                        .source(Arrays.stream(TraceTopic.Source.values())
                                .filter(source -> source.getValue().equals(row.get("source", String.class)))
                                .findFirst().orElseThrow())
                        .runId(Optional.ofNullable(row.get("run_id", String.class)).map(UUID::fromString)
                                .orElse(null))
                        .build()))
                .collectList())
                .block();
    }

    /**
     * The arrival row of each trace, built from the trace ids alone: the created time is the one the fixtures give its
     * statuses ({@link TopicVectorsFixtures#traceCreatedAt}), so a missing vector or row fails the comparison.
     */
    public List<TraceTopic> expectedArrivalRows(String workspaceId, UUID projectId, Map<UUID, UUID> topicOfTrace) {
        return topicOfTrace.entrySet().stream()
                .map(entry -> TraceTopic.builder()
                        .workspaceId(workspaceId)
                        .projectId(projectId)
                        .traceId(entry.getKey())
                        .traceCreatedAt(TopicVectorsFixtures.traceCreatedAt(entry.getKey()))
                        .topicId(entry.getValue())
                        .source(TraceTopic.Source.ARRIVAL)
                        .runId(null)
                        .build())
                .toList();
    }

    /** Saves a discovery run's list for the project, as the run's save writes it: all arrival reads of a list. */
    public void saveList(String workspaceId, UUID projectId, List<Topic> topics, PrototypeVectors otherVectors) {
        var runId = TopicsTestData.newId();
        var savedAt = Instant.now();
        template.inTransaction(WRITE, handle -> {
            var runDAO = handle.attach(TopicProjectDAO.class);
            TopicsTestData.startRun(runDAO, workspaceId, projectId, runId, TopicProject.RunMode.DISCOVERY, savedAt);
            runDAO.saveList(workspaceId, projectId, null, runId, savedAt, savedAt, otherVectors);
            if (!topics.isEmpty()) {
                handle.attach(TopicDAO.class).insertTopics(topics);
            }
            runDAO.markSaved(workspaceId, projectId, runId, savedAt);
            return null;
        });
    }

    /** A live topic with one prototype at the stub vector of {@code text}, born {@code night} days after 2026-01-01. */
    public static Topic topic(String workspaceId, UUID projectId, int night, String text) {
        return Topic.builder()
                .id(TopicsTestData.newId())
                .workspaceId(workspaceId)
                .projectId(projectId)
                .name(RandomStringUtils.secure().nextAlphanumeric(10))
                .definition(RandomStringUtils.secure().nextAlphanumeric(30))
                .born(LocalDate.of(2026, 1, 1).plusDays(night))
                .size(10)
                .vectors(new PrototypeVectors(List.of(TopicVectorsFixtures.expectedVector(text))))
                .build();
    }

    /** Known-Other prototype vectors at the stub vectors of {@code texts}. */
    public static PrototypeVectors others(String... texts) {
        return new PrototypeVectors(Arrays.stream(texts).map(TopicVectorsFixtures::expectedVector).toList());
    }

    /**
     * A summary whose stub vector sits at {@code offset} (0 to 999) on a cycle: {@link TopicVectorsFixtures#rawVector}
     * depends only on the text's hash modulo 1,000, and these texts differ only in their last char, so their hashes
     * differ by the offsets. The cosine of two of them depends only on the distance of their offsets around the cycle.
     */
    public static String intent(int offset) {
        return "intent %c".formatted((char) ('一' + offset));
    }

    public static double cosine(String first, String second) {
        var a = TopicVectorsFixtures.expectedVector(first);
        var b = TopicVectorsFixtures.expectedVector(second);
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }

    /**
     * A tasks directory with the bundled {@code trace_summary} applying from 2020, so the vectors tick reads statuses
     * of any test time.
     */
    public static Path writeTasks() {
        try (var bundled = TopicVectorsTestSupport.class.getClassLoader()
                .getResourceAsStream("%s/trace_summary.yaml".formatted(CLASSPATH_DIRECTORY))) {
            var summary = new String(bundled.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceFirst("(?m)^applies_from: .*$", "applies_from: 2020-01-01T00:00:00Z");
            var directory = Files.createTempDirectory("topics-tasks");
            Files.writeString(directory.resolve("trace_summary.yaml"), summary);
            return directory;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
