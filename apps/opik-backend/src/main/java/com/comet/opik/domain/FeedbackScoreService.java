package com.comet.opik.domain;

import com.comet.opik.api.DeleteFeedbackScore;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.FeedbackScoreNames;
import com.comet.opik.api.Project;
import com.comet.opik.api.ScoreDestination;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.events.FeedbackScoresCreated;
import com.comet.opik.api.events.FeedbackScoresDeleted;
import com.comet.opik.domain.evaluators.JudgeScoreVersionDAO;
import com.comet.opik.domain.threads.TraceThreadService;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.WorkspaceUtils;
import com.google.common.base.Preconditions;
import com.google.common.eventbus.EventBus;
import com.google.inject.ImplementedBy;
import com.google.inject.Singleton;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItemThread;
import static com.comet.opik.api.ScoreDestination.ASSERTION_RESULTS;
import static com.comet.opik.utils.ErrorUtils.failWithNotFound;
import static java.util.stream.Collectors.groupingBy;

@ImplementedBy(FeedbackScoreServiceImpl.class)
public interface FeedbackScoreService {

    Mono<Void> scoreTrace(UUID traceId, FeedbackScore score);
    Mono<Void> scoreSpan(UUID spanId, FeedbackScore score);

    Mono<Void> scoreBatchOfSpans(List<FeedbackScoreBatchItem> scores);

    /**
     * Stores the scores on spans or traces of the given project, which the caller resolved in the request's
     * workspace: the score items' project names are ignored. A score of the same entity, name and author replaces the
     * previous one.
     */
    Mono<Void> scoreBatchOfProject(EntityType entityType, UUID projectId, List<FeedbackScoreBatchItem> scores);

    Mono<Void> scoreBatchOfTraces(List<FeedbackScoreBatchItem> scores);

    Mono<Void> deleteSpanScore(UUID id, DeleteFeedbackScore score);
    Mono<Void> deleteTraceScore(UUID id, DeleteFeedbackScore score);

    Mono<FeedbackScoreNames> getTraceFeedbackScoreNames(UUID projectId);

    Mono<FeedbackScoreNames> getSpanFeedbackScoreNames(UUID projectId, SpanType type);

    Mono<FeedbackScoreNames> getExperimentsFeedbackScoreNames(Set<UUID> experimentIds,
            @Nullable UUID projectId);

    Mono<FeedbackScoreNames> getProjectsFeedbackScoreNames(Set<UUID> projectIds);

    Mono<Void> scoreBatchOfThreads(List<FeedbackScoreBatchItemThread> scores);

    Mono<Void> deleteThreadScores(String projectName, String threadId, Set<String> names, String author,
            UUID sourceQueueId);

    Mono<FeedbackScoreNames> getTraceThreadsFeedbackScoreNames(UUID projectId);

    Mono<Void> deleteByTraceIds(Set<UUID> traceIds, UUID projectId);

    Mono<Void> deleteBySpanIds(Set<UUID> spanIds, UUID projectId);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class FeedbackScoreServiceImpl implements FeedbackScoreService {

    private final @NonNull FeedbackScoreDAO dao;
    private final @NonNull AssertionResultService assertionResultService;
    private final @NonNull SpanDAO spanDAO;
    private final @NonNull TraceDAO traceDAO;
    private final @NonNull ProjectService projectService;
    private final @NonNull TraceThreadService traceThreadService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull EventBus eventBus;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull JudgeScoreVersionDAO judgeScoreVersionDAO;

    @Builder(toBuilder = true)
    record ProjectDto<T extends FeedbackScoreItem>(Project project, List<T> scores) {
    }

    @Override
    public Mono<Void> scoreTrace(@NonNull UUID traceId, @NonNull FeedbackScore score) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            idGenerator.validateIdNotInFuture(traceId, EntityType.TRACE.getType());
            idGenerator.validateIdNotInFutureIfPresent(score.sourceQueueId(), "annotation queue");
            return traceDAO.getProjectIdFromTrace(traceId)
                    .switchIfEmpty(Mono.error(failWithNotFound("Trace", traceId)))
                    .flatMap(projectId -> getAuthor()
                            .flatMap(author -> dao.scoreEntity(EntityType.TRACE, traceId, score, projectId,
                                    author.orElse(null)))
                            .doOnSuccess(__ -> eventBus.post(
                                    new FeedbackScoresCreated(Set.of(traceId), EntityType.TRACE, workspaceId, userName,
                                            projectId, Set.of(score.name())))))
                    .then();
        });
    }

    @Override
    public Mono<Void> scoreSpan(@NonNull UUID spanId, @NonNull FeedbackScore score) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            idGenerator.validateIdNotInFuture(spanId, EntityType.SPAN.getType());
            idGenerator.validateIdNotInFutureIfPresent(score.sourceQueueId(), "annotation queue");
            return spanDAO.getProjectIdFromSpan(spanId)
                    .switchIfEmpty(Mono.error(failWithNotFound("Span", spanId)))
                    .flatMap(projectId -> getAuthor()
                            .flatMap(author -> dao.scoreEntity(EntityType.SPAN, spanId, score, projectId,
                                    author.orElse(null)))
                            .doOnSuccess(__ -> eventBus.post(
                                    new FeedbackScoresCreated(Set.of(spanId), EntityType.SPAN, workspaceId, userName,
                                            projectId))))
                    .then();
        });
    }

    @Override
    public Mono<Void> scoreBatchOfSpans(@NonNull List<FeedbackScoreBatchItem> scores) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);
            Set<UUID> entityIds = scores.stream().map(FeedbackScoreBatchItem::id).collect(Collectors.toSet());

            return processScoreBatch(EntityType.SPAN, scores)
                    .doOnSuccess(__ -> {
                        if (!entityIds.isEmpty()) {
                            eventBus.post(new FeedbackScoresCreated(entityIds, EntityType.SPAN, workspaceId, userName));
                        }
                    });
        });
    }

    @Override
    public Mono<Void> scoreBatchOfProject(@NonNull EntityType entityType, @NonNull UUID projectId,
            @NonNull List<FeedbackScoreBatchItem> scores) {
        if (scores.isEmpty()) {
            return Mono.empty();
        }
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);
            var projectScores = scores.stream()
                    .map(score -> {
                        idGenerator.validateIdNotInFuture(score.id(), entityType.getType(), workspaceId);
                        return score.toBuilder().projectId(projectId).build();
                    })
                    .toList();
            Set<UUID> entityIds = projectScores.stream().map(FeedbackScoreBatchItem::id).collect(Collectors.toSet());
            Set<String> scoreNames = feedbackScoreNames(projectScores);

            return getAuthor()
                    .flatMap(author -> saveScores(entityType, projectScores, author))
                    .doOnSuccess(__ -> eventBus.post(new FeedbackScoresCreated(entityIds, entityType, workspaceId,
                            userName, projectId, scoreNames)))
                    .then();
        });
    }

    @Override
    public Mono<Void> scoreBatchOfTraces(@NonNull List<FeedbackScoreBatchItem> scores) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);
            Set<UUID> entityIds = scores.stream().map(FeedbackScoreBatchItem::id).collect(Collectors.toSet());

            Set<String> scoreNames = feedbackScoreNames(scores);

            return processScoreBatch(EntityType.TRACE, scores)
                    .doOnSuccess(__ -> {
                        if (!entityIds.isEmpty()) {
                            eventBus.post(new FeedbackScoresCreated(entityIds, EntityType.TRACE, workspaceId,
                                    userName, null, scoreNames));
                        }
                    });
        });
    }

    private Mono<Void> processScoreBatch(EntityType entityType, List<FeedbackScoreBatchItem> scores) {

        if (scores.isEmpty()) {
            return Mono.empty();
        }

        // group scores by project name to resolve project itemIds
        Map<String, List<FeedbackScoreItem>> scoresPerProject = scores
                .stream()
                .map(score -> {
                    idGenerator.validateIdNotInFuture(score.id(), entityType.getType()); // validate span/trace id
                    idGenerator.validateIdNotInFutureIfPresent(score.sourceQueueId(), "annotation queue");

                    return score.toBuilder()
                            .projectName(WorkspaceUtils.getProjectName(score.projectName()))
                            .build();
                })
                .collect(groupingBy(FeedbackScoreItem::projectName));

        return projectService.retrieveByNamesOrCreate(scoresPerProject.keySet())
                .map(ProjectService::groupByName)
                .map(projectMap -> mergeProjectsAndScores(projectMap, scoresPerProject))
                .flatMap(projects -> saveScoreBatch(entityType, projects)) // score all scores
                .then();
    }

    /**
     * Names of the scores that will be visible in {@code feedback_scores}, for the routing freshness check.
     *
     * <p>Assertion-destined items are excluded: they are written to {@code assertion_results} instead, so a
     * consumer told to expect one would re-read for a score that is never going to appear there, and give
     * up only after exhausting its retries.
     */
    private Set<String> feedbackScoreNames(List<? extends FeedbackScoreItem> scores) {
        return scores.stream()
                .filter(score -> score.scoreDestination() == ScoreDestination.FEEDBACK_SCORES)
                .map(FeedbackScoreItem::name)
                .collect(Collectors.toSet());
    }

    private <T extends FeedbackScoreItem> Mono<Long> saveScoreBatch(
            EntityType entityType, List<ProjectDto<T>> projects) {
        return getAuthor()
                .flatMap(author -> Flux.fromIterable(projects)
                        .flatMap(projectDto -> saveScores(entityType, projectDto.scores(), author))
                        .reduce(0L, Long::sum));
    }

    private Mono<Long> saveScores(EntityType entityType, List<? extends FeedbackScoreItem> scores,
            Optional<String> author) {
        var partitioned = scores.stream()
                .collect(Collectors.partitioningBy(s -> ASSERTION_RESULTS == s.scoreDestination()));

        var assertionScores = partitioned.get(true);
        var regularScores = partitioned.get(false);

        Mono<Long> insertRegular = CollectionUtils.isEmpty(regularScores)
                ? Mono.just(0L)
                : dao.scoreBatchOf(entityType, regularScores, author.orElse(null));

        Mono<Long> insertAssertions = CollectionUtils.isEmpty(assertionScores)
                ? Mono.just(0L)
                : assertionResultService.insertBatch(entityType, assertionScores);

        return Mono.zip(insertRegular, insertAssertions, Long::sum);
    }

    private <T extends FeedbackScoreItem> List<ProjectDto<T>> mergeProjectsAndScores(
            Map<String, Project> projectMap,
            Map<String, List<T>> scoresPerProject) {
        return scoresPerProject.keySet()
                .stream()
                .map(projectName -> {
                    Project project = projectMap.get(projectName);
                    return new ProjectDto<>(
                            project,
                            scoresPerProject.get(projectName)
                                    .stream()
                                    .map(item -> switch (item) {
                                        case FeedbackScoreBatchItem tracingItem -> tracingItem.toBuilder()
                                                .projectId(project.id()) // set projectId
                                                .build();
                                        case FeedbackScoreBatchItemThread threadItem -> threadItem.toBuilder()
                                                .projectId(project.id()) // set projectId
                                                .build();
                                    }) // set projectId
                                    .map(item -> (T) item)
                                    .toList());
                })
                .toList();
    }

    @Override
    public Mono<Void> deleteSpanScore(UUID id, DeleteFeedbackScore score) {
        return deleteScoreAndNotify(EntityType.SPAN, id, score);
    }

    @Override
    public Mono<Void> deleteTraceScore(UUID id, DeleteFeedbackScore score) {
        return deleteScoreAndNotify(EntityType.TRACE, id, score);
    }

    /**
     * Deletes the score and emits {@link FeedbackScoresDeleted} carrying the entity's project (for per-project
     * pruning downstream). The project is resolved lazily at subscription time and best-effort: if it is empty or
     * the lookup fails, the delete still runs with a {@code null} projectId (the listener then falls back to the
     * {@code trace_id}/{@code id} skip index).
     */
    private Mono<Void> deleteScoreAndNotify(EntityType entityType, UUID entityId, DeleteFeedbackScore score) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return resolveProjectId(entityType, entityId)
                    .map(Optional::of)
                    .defaultIfEmpty(Optional.empty())
                    .onErrorResume(e -> {
                        log.warn("Failed to resolve projectId for '{}' '{}' before score delete; "
                                + "continuing without project scope", entityType, entityId, e);
                        return Mono.just(Optional.empty());
                    })
                    // Scoped to the resolved project, so an entity id that also exists in another project keeps
                    // that project's scores. Unscoped when the entity can't be found.
                    .flatMap(projectId -> deleteJudgeScoreVersions(entityType, entityId, score, projectId.orElse(null))
                            .then(Mono.defer(() -> dao.deleteScoreFrom(entityType, entityId, score,
                                    projectId.orElse(null))))
                            .doOnSuccess(__ -> eventBus.post(new FeedbackScoresDeleted(Set.of(entityId), entityType,
                                    workspaceId, userName, projectId.orElse(null)))));
        });
    }

    /**
     * First, because it reads the visible score to know if a judge gave it, and so that a failure here leaves that score
     * in place and the caller can repeat the delete. Only trace judges have score versions. A delete for an annotation
     * queue only removes what people scored in it, never a judge's score.
     */
    private Mono<Void> deleteJudgeScoreVersions(EntityType entityType, UUID entityId, DeleteFeedbackScore score,
            UUID projectId) {
        return entityType != EntityType.TRACE || score.sourceQueueId() != null
                ? Mono.empty()
                : judgeScoreVersionDAO.deleteByVisibleScore(entityId, score.name(), score.author(), projectId);
    }

    private Mono<UUID> resolveProjectId(EntityType entityType, UUID entityId) {
        return switch (entityType) {
            case SPAN -> spanDAO.getProjectIdFromSpan(entityId);
            case TRACE -> traceDAO.getProjectIdFromTrace(entityId);
            default -> Mono.empty();
        };
    }

    @Override
    public Mono<FeedbackScoreNames> getTraceFeedbackScoreNames(UUID projectId) {
        if (projectId == null) {
            // Allow only for private access
            boolean isPublic = Optional.ofNullable(requestContext.get().getVisibility())
                    .map(v -> v == Visibility.PUBLIC)
                    .orElse(false);

            if (isPublic) {
                return Mono.error(new ClientErrorException("Project ID is required for public access",
                        Response.Status.BAD_REQUEST));
            }
        } else {
            // Will throw an error in case we try to get private project with public visibility
            projectService.get(projectId);
        }

        return dao.getTraceFeedbackScoreNames(projectId)
                .map(names -> names.stream()
                        .map(name -> FeedbackScoreNames.ScoreName.builder().name(name).build())
                        .toList())
                .map(FeedbackScoreNames::new);
    }

    @Override
    public Mono<FeedbackScoreNames> getSpanFeedbackScoreNames(@NonNull UUID projectId, SpanType type) {
        // Will throw an error in case we try to get private project with public visibility
        projectService.get(projectId);
        return dao.getSpanFeedbackScoreNames(projectId, type)
                .map(names -> names.stream()
                        .map(name -> FeedbackScoreNames.ScoreName.builder().name(name).build())
                        .toList())
                .map(FeedbackScoreNames::new);
    }

    @Override
    public Mono<FeedbackScoreNames> getExperimentsFeedbackScoreNames(Set<UUID> experimentIds, UUID projectId) {
        return dao.getExperimentsFeedbackScoreNames(experimentIds, projectId)
                .map(scores -> scores.stream()
                        .map(score -> FeedbackScoreNames.ScoreName.builder()
                                .name(score.name())
                                .type(score.type())
                                .build())
                        .toList())
                .map(FeedbackScoreNames::new);
    }

    @Override
    public Mono<FeedbackScoreNames> getProjectsFeedbackScoreNames(Set<UUID> projectIds) {
        return dao.getProjectsFeedbackScoreNames(projectIds)
                .map(names -> names.stream()
                        .map(name -> FeedbackScoreNames.ScoreName.builder().name(name).build())
                        .toList())
                .map(FeedbackScoreNames::new);
    }

    @Override
    public Mono<Void> scoreBatchOfThreads(@NonNull List<FeedbackScoreBatchItemThread> scores) {
        return processThreadsScoreBatch(scores);
    }

    @Override
    public Mono<Void> deleteThreadScores(@NonNull String projectName, @NonNull String threadId,
            @NonNull Set<String> names, String author, UUID sourceQueueId) {
        Preconditions.checkArgument(!StringUtils.isBlank(projectName), "Project name cannot be blank");
        Preconditions.checkArgument(!StringUtils.isBlank(threadId), "Thread ID cannot be blank");

        if (names.isEmpty()) {
            log.info("No names provided for deletion of scores for threadId '{}' in projectName '{}'", threadId,
                    projectName);
            return Mono.empty();
        }

        return getProject(projectName)
                .flatMap(projectId -> traceThreadService.getThreadModelId(projectId, threadId)
                        .flatMap(threadModelId -> dao.deleteByEntityIdAndNames(EntityType.THREAD, threadModelId, names,
                                author, sourceQueueId))
                        .switchIfEmpty(Mono.defer(() -> {
                            log.info("ThreadId '{}' not found in project '{}'. No scores deleted.", threadId,
                                    projectId);
                            return Mono.empty();
                        }))
                        .doOnNext(count -> log.info("Deleted '{}' scores for threadId '{}' in projectId '{}'", count,
                                threadId,
                                projectId)))
                .then();
    }

    @Override
    public Mono<FeedbackScoreNames> getTraceThreadsFeedbackScoreNames(UUID projectId) {
        return dao.getProjectsTraceThreadsFeedbackScoreNames(projectId == null ? List.of() : List.of(projectId))
                .map(names -> names.stream()
                        .map(name -> FeedbackScoreNames.ScoreName.builder().name(name).build())
                        .toList())
                .map(FeedbackScoreNames::new);
    }

    @Override
    public Mono<Void> deleteByTraceIds(@NonNull Set<UUID> traceIds, UUID projectId) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return dao.deleteByEntityIds(EntityType.TRACE, traceIds, projectId)
                    .doOnSuccess(__ -> eventBus.post(
                            new FeedbackScoresDeleted(traceIds, EntityType.TRACE, workspaceId, userName, projectId)));
        });
    }

    @Override
    public Mono<Void> deleteBySpanIds(@NonNull Set<UUID> spanIds, UUID projectId) {
        if (spanIds.isEmpty()) {
            return Mono.empty();
        }

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return dao.deleteByEntityIds(EntityType.SPAN, spanIds, projectId)
                    .doOnSuccess(__ -> eventBus.post(
                            new FeedbackScoresDeleted(spanIds, EntityType.SPAN, workspaceId, userName, projectId)));
        });
    }

    private Mono<Optional<String>> getAuthor() {
        return Mono.deferContextual(context -> {
            try {
                String userName = context.get(RequestContext.USER_NAME);
                return Mono.just(Optional.of(userName));
            } catch (NoSuchElementException e) {
                log.info("Could not retrieve author from context", e);
                return Mono.just(Optional.empty());
            }
        });
    }

    private Mono<UUID> getProject(String projectName) {
        return Mono.deferContextual(context -> Mono.fromCallable(() -> {
            String workspaceId = context.get(RequestContext.WORKSPACE_ID);

            return projectService.findByNames(workspaceId, List.of(projectName)).stream().findFirst();
        }).flatMap(project -> {
            if (project.isEmpty()) {
                log.info("Project '{}' not found in workspace '{}'", projectName,
                        context.get(RequestContext.WORKSPACE_ID));
                return Mono.empty();
            }

            return Mono.just(project.get().id());
        }));
    }

    private Mono<Void> processThreadsScoreBatch(List<FeedbackScoreBatchItemThread> scores) {

        if (scores.isEmpty()) {
            log.info("No scores provided for batch processing of threads");
            return Mono.empty();
        }

        // group scores by project name to resolve project itemIds
        Map<String, List<FeedbackScoreBatchItemThread>> scoresPerProject = scores
                .stream()
                .map(score -> score.toBuilder()
                        .projectName(WorkspaceUtils.getProjectName(score.projectName()))
                        .build())
                .collect(groupingBy(FeedbackScoreItem::projectName));

        return projectService.retrieveByNamesOrCreate(scoresPerProject.keySet())
                .map(ProjectService::groupByName)
                .map(projectMap -> mergeProjectsAndScores(projectMap, scoresPerProject))
                .flatMap(this::saveThreadScoreBatch) // save all scores
                .doOnSuccess(count -> log.info("Saved '{}' thread scores in batch", count))
                .then();
    }

    private Mono<Long> saveThreadScoreBatch(List<ProjectDto<FeedbackScoreBatchItemThread>> projects) {
        return getAuthor()
                .flatMap(author -> saveThreadScoreBatch(projects, author.orElse(null)));
    }

    private Mono<Long> saveThreadScoreBatch(List<ProjectDto<FeedbackScoreBatchItemThread>> projects,
            @Nullable String author) {
        return Flux.fromIterable(projects)
                .flatMap(projectDto -> {
                    // Collect unique thread IDs from the scores
                    Set<String> threadIds = projectDto.scores()
                            .stream()
                            .map(FeedbackScoreItem::threadId)
                            .collect(Collectors.toSet());

                    // resolve all thread model IDs in a single bulk get-or-create instead of one per thread
                    return traceThreadService.getOrCreateThreadIds(projectDto.project().id(), threadIds)
                            .map(threadIdMap -> bindThreadModelId(projectDto, threadIdMap))
                            .filter(projectDtoWithThreads -> !projectDtoWithThreads.scores().isEmpty())
                            // Thread status validation removed - feedback scores can now be added to threads
                            // regardless of their active/inactive status. The status concept is kept only
                            // for online scoring cooling period.
                            .flatMap(
                                    validatedProjectDto -> dao
                                            .scoreBatchOfThreads(validatedProjectDto.scores(), author)
                                            .flatMap(count -> postThreadScoresCreated(validatedProjectDto)
                                                    .thenReturn(count)));
                })
                .reduce(0L, Long::sum);
    }

    /**
     * Posted per project rather than per batch: the event carries a project id, and one batch may span
     * several projects. The entity ids are the resolved thread <em>model</em> ids, which is what
     * {@code feedback_scores.entity_id} holds for threads, so a consumer can read the scores back by them.
     */
    private Mono<Void> postThreadScoresCreated(ProjectDto<FeedbackScoreBatchItemThread> projectDto) {
        return Mono.deferContextual(ctx -> {
            Set<UUID> threadModelIds = projectDto.scores()
                    .stream()
                    .map(FeedbackScoreItem::id)
                    .collect(Collectors.toSet());

            Set<String> scoreNames = feedbackScoreNames(projectDto.scores());

            eventBus.post(new FeedbackScoresCreated(threadModelIds, EntityType.THREAD,
                    ctx.get(RequestContext.WORKSPACE_ID), ctx.get(RequestContext.USER_NAME),
                    projectDto.project().id(), scoreNames));

            return Mono.empty();
        });
    }

    private ProjectDto<FeedbackScoreBatchItemThread> bindThreadModelId(
            ProjectDto<FeedbackScoreBatchItemThread> projectDto, Map<String, UUID> threadIdMap) {
        return projectDto.toBuilder()
                .project(projectDto.project())
                .scores(projectDto.scores()
                        .stream()
                        .map(score -> score.toBuilder()
                                .id(threadIdMap.get(score.threadId())) // set thread model id
                                .build())
                        .collect(Collectors.toList()))
                .build();
    }
}
