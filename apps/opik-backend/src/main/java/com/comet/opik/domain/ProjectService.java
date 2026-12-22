package com.comet.opik.domain;

import com.comet.opik.api.Page;
import com.comet.opik.api.Project;
import com.comet.opik.api.Project.ProjectPage;
import com.comet.opik.api.ProjectIdLastUpdated;
import com.comet.opik.api.ProjectStatsSummary;
import com.comet.opik.api.ProjectUpdate;
import com.comet.opik.api.UsageProjectsResponse.WorkspaceProjectName;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.events.ProjectsDeleted;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingFactoryProjects;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.domain.stats.StatsMapper;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.utils.BinaryOperatorUtils;
import com.comet.opik.utils.ErrorUtils;
import com.comet.opik.utils.WorkspaceUtils;
import com.google.common.collect.Lists;
import com.google.common.eventbus.EventBus;
import com.google.inject.ImplementedBy;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.api.ProjectStats.ProjectStatItem;
import static com.comet.opik.api.ProjectStatsSummary.ProjectStatsSummaryItem;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static java.util.stream.Collectors.toMap;

@ImplementedBy(ProjectServiceImpl.class)
public interface ProjectService {

    String DEFAULT_PROJECT = "Default Project";
    String DEFAULT_WORKSPACE_NAME = "default";
    String DEFAULT_WORKSPACE_ID = "0190babc-62a0-71d2-832a-0feffa4676eb";
    String DEFAULT_ORGANIZATION_ID = "01a1a1c9-b569-7b5b-9c5c-1aa254d42e50";
    String DEFAULT_USER = "admin";

    Project create(Project project);

    Project update(UUID id, ProjectUpdate project);

    Project get(UUID id);

    Project get(UUID id, String workspaceId);

    void delete(UUID id);

    void delete(Set<UUID> ids);

    Page<Project> find(int page, int size, ProjectCriteria criteria, List<SortingField> sortingFields);

    List<Project> findByIds(String workspaceId, Set<UUID> ids);

    List<WorkspaceProjectName> findAcrossWorkspaces(Set<String> workspaceIds, Set<UUID> projectIds, String name,
            int limit);

    Mono<Set<UUID>> findProjectIdsByWorkspace();

    /** Every workspace with a project, sorted. For jobs that run across workspaces. */
    List<String> findWorkspaceIds();

    List<Project> findByNames(String workspaceId, List<String> names);

    /** The id and name of the projects with these names, without the rest of each project. */
    List<ProjectIdName> findIdNamesByNames(String workspaceId, List<String> names);

    Optional<UUID> findProjectIdByName(String workspaceId, String projectName);

    Mono<Optional<UUID>> resolveProjectId(String projectName);

    Map<UUID, String> findIdToNameByIds(String workspaceId, Set<UUID> ids);

    Mono<Map<UUID, String>> findNamesByIdsAcrossWorkspaces(Set<UUID> ids);

    /** UTC date the install was created, from its earliest project; empty when there are no projects. */
    Mono<Optional<LocalDate>> findInstallationDate();

    Mono<Set<UUID>> getDemoProjectIdsInWorkspaces(Set<String> workspaceIds);

    Mono<Project> getOrCreate(String projectName);

    Project getOrCreate(String workspaceId, String projectName, String userName);

    Project retrieveByName(String projectName, boolean includeStats);

    Mono<List<Project>> retrieveByNamesOrCreate(Set<String> projectNames);

    void recordLastUpdatedTrace(String workspaceId, Collection<ProjectIdLastUpdated> lastUpdatedTraces);

    Mono<Optional<UUID>> resolveProjectIdOrCreate(@Nullable UUID projectId, @Nullable String projectName);

    Mono<UUID> resolveProjectIdAndVerifyVisibility(UUID projectId, String projectName);

    UUID validateProjectIdentifier(UUID projectId, String projectName, String workspaceId);

    ProjectStatsSummary getStats(int page, int size, @NonNull ProjectCriteria criteria,
            @NonNull List<SortingField> sortingFields);

    Mono<Project> getOrFail(@NonNull UUID id);

    void validateProjectIdExists(UUID projectId, String workspaceId);

    static Map<String, Project> groupByName(List<Project> projects) {
        return groupByName(projects, WorkspaceUtils::stripProjectName);
    }

    static <T> Map<String, T> groupByName(List<T> projects, Function<T, String> strippedName) {
        // Keyed by the stripped name because callers look up with WorkspaceUtils.getProjectName, which strips, while
        // MySQL's PAD SPACE collation still matches a stored name with trailing spaces.
        return projects.stream().collect(Collectors.toMap(
                strippedName,
                Function.identity(),
                BinaryOperatorUtils.last(),
                () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER)));
    }
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class ProjectServiceImpl implements ProjectService {

    record ProjectRecordSet(List<Project> content, long total) {
    }

    private static final String PROJECT_ALREADY_EXISTS = "Project already exists";

    // recordLastUpdatedTrace populates projects.last_updated_trace_at from the trace timestamp, so sorting by last
    // trace reads it straight from MySQL instead of querying ClickHouse. Projects without traces have it NULL, so we
    // fall back to last_updated_at, matching the previous behavior while keeping this a single DB query.
    private static final String LAST_UPDATED_TRACE_AT_SORT = "COALESCE(last_updated_trace_at, last_updated_at)";
    private static final Map<String, String> SORTING_FIELD_MAPPING = Map.of(
            SortableFields.LAST_UPDATED_TRACE_AT, LAST_UPDATED_TRACE_AT_SORT);

    private static final int DEMO_PROJECT_WORKSPACE_CHUNK_SIZE = 1_000;
    private static final int ID_LOOKUP_CHUNK_SIZE = 1_000;

    private final @NonNull TransactionTemplate template;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull TraceDAO traceDAO;
    private final @NonNull SortingFactoryProjects sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull AnalyticsService analyticsService;
    private final @NonNull EventBus eventBus;

    private NotFoundException createNotFoundError() {
        String message = "Project not found";
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

    /**
     * Guards the {@code projects.name} column for callers that bypass request validation ({@code @Size}), e.g.
     * OpenTelemetry. Counts code points like the column and the OpenTelemetry check, so it never
     * rejects a name those accept; request validation counts UTF-16 units, which is stricter, never looser.
     */
    private static void validateProjectNameLength(String name) {
        if (name != null && name.codePointCount(0, name.length()) > Project.NAME_MAX_LENGTH) {
            String message = "Project name length must not exceed '%d'".formatted(Project.NAME_MAX_LENGTH);
            throw new BadRequestException(message,
                    Response.status(Response.Status.BAD_REQUEST).entity(new ErrorMessage(List.of(message))).build());
        }
    }

    @Override
    public Project create(@NonNull Project project) {
        UUID projectId = idGenerator.generateId();
        String userName = requestContext.get().getUserName();
        String workspaceId = requestContext.get().getWorkspaceId();
        // Stripped like trace and span creation (WorkspaceUtils.getProjectName), so both resolve to the same project.
        // Implicit creation keeps the name its caller resolved, so its lookup and insert agree.
        var strippedProject = project.toBuilder().name(WorkspaceUtils.stripProjectName(project)).build();

        return createProject(strippedProject, projectId, userName, workspaceId);
    }

    private Project createProject(Project project, UUID projectId, String userName, String workspaceId) {
        IdGenerator.validateVersion(projectId, "project");
        validateProjectNameLength(project.name());

        var newProject = project.toBuilder()
                .id(projectId)
                .createdBy(userName)
                .lastUpdatedBy(userName)
                .build();

        try {
            template.inTransaction(WRITE, handle -> {

                var repository = handle.attach(ProjectDAO.class);

                repository.save(workspaceId, newProject);

                return newProject;
            });

            analyticsService.trackEvent("project_created", Map.of(
                    "project_id", newProject.id().toString(),
                    "project_name", newProject.name(),
                    "workspace_id", workspaceId,
                    "user_name", userName,
                    "date", Instant.now().toString()), userName);

            return get(newProject.id(), workspaceId);
        } catch (UnableToExecuteStatementException e) {
            if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                throw newConflict();
            } else {
                throw e;
            }
        }
    }

    private EntityAlreadyExistsException newConflict() {
        log.info(PROJECT_ALREADY_EXISTS);
        return new EntityAlreadyExistsException(new ErrorMessage(List.of(PROJECT_ALREADY_EXISTS)));
    }

    @Override
    public Project update(@NonNull UUID id, @NonNull ProjectUpdate projectUpdate) {
        String userName = requestContext.get().getUserName();
        String workspaceId = requestContext.get().getWorkspaceId();
        String name = StringUtils.strip(projectUpdate.name());
        validateProjectNameLength(name);

        try {
            template.inTransaction(WRITE, handle -> {

                var repository = handle.attach(ProjectDAO.class);

                Project project = repository.fetch(id, workspaceId)
                        .orElseThrow(this::createNotFoundError);

                repository.update(project.id(),
                        workspaceId,
                        name,
                        projectUpdate.description(),
                        projectUpdate.visibility(),
                        userName);

                return null;
            });

            return get(id, workspaceId);
        } catch (UnableToExecuteStatementException e) {
            if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                throw newConflict();
            } else {
                throw e;
            }
        }
    }

    @Override
    public Project get(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return Optional.of(get(id, workspaceId))
                .flatMap(project -> verifyVisibility(project, requestContext.get().getVisibility()))
                .orElseThrow(() -> ErrorUtils.failWithNotFound("Project", id));
    }

    @Override
    public Mono<Project> getOrFail(@NonNull UUID id) {
        return Mono.deferContextual(contextView -> {
            String workspaceId = contextView.get(RequestContext.WORKSPACE_ID);
            Visibility visibility = contextView.get(RequestContext.VISIBILITY);

            return Mono.fromCallable(() -> Optional.of(get(id, workspaceId))
                    .flatMap(project -> verifyVisibility(project, visibility))
                    .orElseThrow(() -> ErrorUtils.failWithNotFound("Project", id)))
                    .subscribeOn(Schedulers.boundedElastic());
        });
    }

    @Override
    public void validateProjectIdExists(UUID projectId, String workspaceId) {
        if (projectId != null && findByIds(workspaceId, Set.of(projectId)).isEmpty()) {
            throw ErrorUtils.failWithNotFound("Project", projectId);
        }
    }

    @Override
    public Project get(@NonNull UUID id, @NonNull String workspaceId) {
        return template.inTransaction(READ_ONLY, handle -> {

            var repository = handle.attach(ProjectDAO.class);

            return repository.fetch(id, workspaceId).orElseThrow(this::createNotFoundError);
        });
    }

    @Override
    public ProjectStatsSummary getStats(int page, int size, @NonNull ProjectCriteria criteria,
            @NonNull List<SortingField> sortingFields) {

        String workspaceId = requestContext.get().getWorkspaceId();

        List<UUID> projectIds = find(page, size, criteria, sortingFields)
                .content()
                .stream()
                .map(Project::id)
                .toList();

        Map<UUID, Map<String, Object>> projectStats = getProjectStats(projectIds, workspaceId, criteria);

        return ProjectStatsSummary.builder()
                .content(
                        projectIds.stream()
                                .map(projectId -> getStats(projectId, projectStats.get(projectId)))
                                .toList())
                .build();
    }

    private ProjectStatsSummaryItem getStats(UUID projectId, Map<String, Object> projectStats) {
        return ProjectStatsSummaryItem.builder()
                .projectId(projectId)
                .feedbackScores(StatsMapper.getStatsFeedbackScores(projectStats))
                .duration(StatsMapper.getStatsDuration(projectStats))
                .totalEstimatedCost(StatsMapper.getStatsTotalEstimatedCost(projectStats))
                .totalEstimatedCostSum(StatsMapper.getStatsTotalEstimatedCostSum(projectStats))
                .usage(StatsMapper.getStatsUsage(projectStats))
                .traceCount(StatsMapper.getStatsTraceCount(projectStats))
                .threadCount(StatsMapper.getStatsThreadCount(projectStats))
                .guardrailsFailedCount(StatsMapper.getStatsGuardrailsFailedCount(projectStats))
                .errorCount(StatsMapper.getStatsErrorCount(projectStats))
                .build();
    }

    @Override
    public void delete(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        boolean deleted = template.inTransaction(WRITE, handle -> {

            var repository = handle.attach(ProjectDAO.class);
            Optional<Project> project = repository.fetch(id, workspaceId);

            if (project.isEmpty()) {
                return false;
            }

            repository.delete(id, workspaceId);

            return true;
        });

        if (deleted) {
            eventBus.post(new ProjectsDeleted(Set.of(id), workspaceId, userName));
        }
    }

    @Override
    public void delete(Set<UUID> ids) {
        if (ids.isEmpty()) {
            log.info("ids list is empty, returning");
            return;
        }

        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        template.inTransaction(WRITE, handle -> {
            handle.attach(ProjectDAO.class).delete(ids, workspaceId);
            return null;
        });

        eventBus.post(new ProjectsDeleted(ids, workspaceId, userName));
    }

    @Override
    public Page<Project> find(int page, int size, @NonNull ProjectCriteria criteria,
            @NonNull List<SortingField> sortingFields) {

        String workspaceId = requestContext.get().getWorkspaceId();
        Visibility visibility = requestContext.get().getVisibility();

        ProjectRecordSet projectRecordSet = template.inTransaction(READ_ONLY, handle -> {

            ProjectDAO repository = handle.attach(ProjectDAO.class);

            int offset = (page - 1) * size;

            return new ProjectRecordSet(
                    repository.find(size, offset, workspaceId, criteria.projectName(), visibility,
                            sortingQueryBuilder.toOrderBySql(sortingFields, SORTING_FIELD_MAPPING)),
                    repository.findCount(workspaceId, criteria.projectName(), visibility));
        });

        if (projectRecordSet.content().isEmpty()) {
            return ProjectPage.empty(page);
        }

        return new ProjectPage(page, projectRecordSet.content().size(), projectRecordSet.total(),
                projectRecordSet.content(), sortingFactory.getSortableFields());
    }

    private Map<UUID, Map<String, Object>> getProjectStats(List<UUID> projectIds, String workspaceId,
            ProjectCriteria criteria) {
        return traceDAO.getStatsByProjectIds(projectIds, workspaceId, criteria.filters(), criteria.fromTime(),
                criteria.toTime())
                .map(stats -> stats.entrySet().stream()
                        .map(entry -> {
                            Map<String, Object> statsMap = entry.getValue().stats()
                                    .stream()
                                    .collect(toMap(ProjectStatItem::getName, ProjectStatItem::getValue));

                            return Map.entry(entry.getKey(), statsMap);
                        })
                        .collect(toMap(Map.Entry::getKey, Map.Entry::getValue)))
                .block();
    }

    @Override
    public List<Project> findByIds(String workspaceId, Set<UUID> ids) {
        if (ids.isEmpty()) {
            log.info("ids list is empty, returning");
            return List.of();
        }

        return template.inTransaction(READ_ONLY, handle -> handle.attach(ProjectDAO.class).findByIds(ids, workspaceId));
    }

    @Override
    public List<WorkspaceProjectName> findAcrossWorkspaces(@NonNull Set<String> workspaceIds, Set<UUID> projectIds,
            String name, int limit) {
        if (workspaceIds.isEmpty()) {
            return List.of();
        }
        String escapedName = StringUtils.isBlank(name) ? null : escapeLike(name.strip());
        return template.inTransaction(READ_ONLY, handle -> handle.attach(ProjectDAO.class)
                .findAcrossWorkspaces(workspaceIds, projectIds, escapedName, limit));
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    @Override
    public Mono<Optional<LocalDate>> findInstallationDate() {
        return Mono.fromCallable(() -> Optional.ofNullable(template.inTransaction(READ_ONLY,
                handle -> handle.attach(ProjectDAO.class).findInstallationTime()))
                .map(time -> time.atZone(ZoneOffset.UTC).toLocalDate()))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Map<UUID, String>> findNamesByIdsAcrossWorkspaces(Set<UUID> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Mono.just(Map.of());
        }
        return Mono.fromCallable(() -> template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(ProjectDAO.class);
            return Lists.partition(List.copyOf(ids), ID_LOOKUP_CHUNK_SIZE)
                    .stream()
                    .flatMap(chunk -> repository.findNamesByIds(chunk).stream())
                    .collect(Collectors.toUnmodifiableMap(WorkspaceProjectName::projectId,
                            WorkspaceProjectName::name));
        })).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Set<UUID>> findProjectIdsByWorkspace() {
        return Mono.deferContextual(ctx -> Mono
                .fromCallable(() -> template.inTransaction(READ_ONLY,
                        handle -> handle.attach(ProjectDAO.class)
                                .findIdsByWorkspaceId(ctx.get(RequestContext.WORKSPACE_ID))))
                .subscribeOn(Schedulers.boundedElastic()));
    }

    @Override
    public List<String> findWorkspaceIds() {
        return template.inTransaction(READ_ONLY, handle -> handle.attach(ProjectDAO.class).findWorkspaceIds());
    }

    @Override
    public List<ProjectIdName> findIdNamesByNames(@NonNull String workspaceId, @NonNull List<String> names) {
        if (names.isEmpty()) {
            return List.of();
        }
        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(ProjectDAO.class).findIdNamesByNames(workspaceId, names));
    }

    @Override
    public List<Project> findByNames(@NonNull String workspaceId, @NonNull List<String> names) {

        if (names.isEmpty()) {
            return List.of();
        }

        return template.inTransaction(READ_ONLY, handle -> {

            var repository = handle.attach(ProjectDAO.class);

            return repository.findByNames(workspaceId, names);
        });
    }

    @Override
    public Optional<UUID> findProjectIdByName(@NonNull String workspaceId, String projectName) {
        if (StringUtils.isBlank(projectName)) {
            return Optional.empty();
        }

        return findByNames(workspaceId, List.of(projectName)).stream()
                .findFirst()
                .map(Project::id);
    }

    @Override
    public Mono<Optional<UUID>> resolveProjectId(String projectName) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            return Mono.fromCallable(() -> findProjectIdByName(workspaceId, projectName))
                    .subscribeOn(Schedulers.boundedElastic());
        });
    }

    @Override
    public Mono<Optional<UUID>> resolveProjectIdOrCreate(@Nullable UUID projectId, @Nullable String projectName) {
        if (projectId != null) {
            return Mono.deferContextual(ctx -> Mono.fromCallable(() -> {
                validateProjectIdExists(projectId, ctx.get(RequestContext.WORKSPACE_ID));
                return Optional.of(projectId);
            }).subscribeOn(Schedulers.boundedElastic()));
        }

        if (StringUtils.isBlank(projectName)) {
            return Mono.just(Optional.empty());
        }

        return getOrCreate(projectName).map(project -> Optional.of(project.id()));
    }

    @Override
    public Map<UUID, String> findIdToNameByIds(String workspaceId, Set<UUID> ids) {
        return findByIds(workspaceId, ids)
                .stream()
                .collect(Collectors.toMap(Project::id, Project::name));
    }

    /**
     * Bounded demo-project lookup: the demo projects belonging to {@code workspaceIds}, and the only such lookup
     * there is. Anything unscoped grows with every signup, since one demo project is created per signup, and a
     * caller would pay for the whole demo population however few workspaces it cares about.
     *
     * <p>Scoping by workspace is what lets {@code projects_workspace_id_name_uk (workspace_id, name)} serve the
     * query, and it bounds the result to the demo projects of those workspaces — a handful each, since
     * {@link DemoData#PROJECTS} is a fixed list.
     *
     * <p>Returning a demo project that saw no activity is harmless: callers test membership, so an id absent from
     * their rows is never consulted.
     *
     * <p>The workspaces are chunked, which keeps the {@code IN} list within the driver's bind-parameter limit
     * however many are passed. A day's active workspaces sit well inside one chunk, so this is a single query in
     * practice rather than a loop.
     */
    @Override
    public Mono<Set<UUID>> getDemoProjectIdsInWorkspaces(Set<String> workspaceIds) {
        if (CollectionUtils.isEmpty(workspaceIds)) {
            return Mono.just(Set.of());
        }
        return Mono.fromCallable(() -> template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(ProjectDAO.class);
            return Lists.partition(List.copyOf(workspaceIds), DEMO_PROJECT_WORKSPACE_CHUNK_SIZE)
                    .stream()
                    .flatMap(chunk -> repository.findByGlobalNames(DemoData.PROJECTS, Set.copyOf(chunk)).stream())
                    .map(Project::id)
                    .collect(Collectors.toUnmodifiableSet());
        })).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<Project> getOrCreate(@NonNull String projectName) {
        return makeMonoContextAware((userName, workspaceId) -> Mono
                .fromCallable(() -> getOrCreate(workspaceId, projectName, userName))
                .subscribeOn(Schedulers.boundedElastic()));
    }

    @Override
    public Project getOrCreate(String workspaceId, String projectName, String userName) {

        return findByNames(workspaceId, List.of(projectName))
                .stream()
                .findFirst()
                .orElseGet(() -> {
                    log.info("Creating project with name '{}' on workspaceId '{}'", projectName, workspaceId);
                    var project = Project.builder()
                            .name(projectName)
                            .visibility(Visibility.PRIVATE)
                            .build();

                    UUID projectId = idGenerator.generateId();

                    try {
                        project = createProject(project, projectId, userName, workspaceId);
                    } catch (EntityAlreadyExistsException conflict) {
                        log.info("Project '{}' was created concurrently on workspaceId '{}', reading it back",
                                projectName, workspaceId);
                        return findByNames(workspaceId, List.of(projectName))
                                .stream()
                                .findFirst()
                                .orElseThrow(() -> conflict);
                    }

                    log.info("Created project with id '{}', name '{}' on workspaceId '{}'", projectId, projectName,
                            workspaceId);
                    return project;
                });
    }

    @Override
    public Project retrieveByName(@NonNull String projectName, boolean includeStats) {
        var workspaceId = requestContext.get().getWorkspaceId();

        Optional<Project> projects = template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(ProjectDAO.class);
            return repository.findByNames(workspaceId, List.of(projectName))
                    .stream().findFirst();
        });

        return projects
                .flatMap(project -> verifyVisibility(project, requestContext.get().getVisibility()))
                .map(project -> includeStats ? enrichWithStats(project, workspaceId) : project)
                .orElseThrow(this::createNotFoundError);
    }

    private Project enrichWithStats(Project project, String workspaceId) {
        Map<UUID, Map<String, Object>> projectStats = getProjectStats(List.of(project.id()),
                workspaceId, ProjectCriteria.builder().build());

        return project.toBuilder()
                .feedbackScores(StatsMapper.getStatsFeedbackScores(projectStats.get(project.id())))
                .usage(StatsMapper.getStatsUsage(projectStats.get(project.id())))
                .duration(StatsMapper.getStatsDuration(projectStats.get(project.id())))
                .totalEstimatedCost(
                        StatsMapper.getStatsTotalEstimatedCost(projectStats.get(project.id())))
                .totalEstimatedCostSum(
                        StatsMapper.getStatsTotalEstimatedCostSum(projectStats.get(project.id())))
                .traceCount(StatsMapper.getStatsTraceCount(projectStats.get(project.id())))
                .guardrailsFailedCount(
                        StatsMapper.getStatsGuardrailsFailedCount(projectStats.get(project.id())))
                .errorCount(StatsMapper.getStatsErrorCount(projectStats.get(project.id())))
                .build();
    }

    @Override
    public Mono<List<Project>> retrieveByNamesOrCreate(Set<String> projectNames) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return checkIfNeededToCreateProjectsWithContext(workspaceId, userName, projectNames) // create projects if needed
                    .then(Mono.fromCallable(() -> getAllProjectsByName(workspaceId, projectNames))
                            .subscribeOn(Schedulers.boundedElastic())); // get all project itemIds
        });
    }

    @Override
    public void recordLastUpdatedTrace(@NonNull String workspaceId,
            Collection<ProjectIdLastUpdated> lastUpdatedTraces) {
        if (CollectionUtils.isEmpty(lastUpdatedTraces)) {
            return;
        }
        template.inTransaction(WRITE,
                handle -> handle.attach(ProjectDAO.class).recordLastUpdatedTrace(workspaceId, lastUpdatedTraces));
    }

    @Override
    public Mono<UUID> resolveProjectIdAndVerifyVisibility(UUID projectId, String projectName) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromCallable(() -> {

                if (projectId != null) {
                    return findByIds(workspaceId, Set.of(projectId))
                            .stream()
                            .findFirst()
                            .orElseThrow(() -> ErrorUtils.failWithNotFound("Project", projectId));
                }

                return findByNames(workspaceId, List.of(projectName))
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> ErrorUtils.failWithNotFoundName("Project", projectName));

            }).subscribeOn(Schedulers.boundedElastic())
                    .flatMap(this::verifyVisibilityAsync)
                    .switchIfEmpty(Mono.error(() -> {
                        if (projectId != null) {
                            return ErrorUtils.failWithNotFound("Project", projectId);
                        }

                        return ErrorUtils.failWithNotFoundName("Project", projectName);
                    }))
                    .map(Project::id);
        });
    }

    private Optional<Project> verifyVisibility(@NonNull Project project, Visibility visibility) {
        boolean publicOnly = Optional.ofNullable(visibility)
                .map(v -> v == Visibility.PUBLIC)
                .orElse(false);

        return Optional.of(project)
                .filter(p -> !publicOnly || p.visibility() == Visibility.PUBLIC);
    }

    private Mono<Project> verifyVisibilityAsync(@NonNull Project project) {
        return Mono.deferContextual(ctx -> {

            boolean publicOnly = Optional.<Visibility>of(ctx.get(RequestContext.VISIBILITY))
                    .map(v -> v == Visibility.PUBLIC)
                    .orElse(false);

            return Mono.justOrEmpty(Optional.of(project))
                    .filter(p -> !publicOnly || p.visibility() == Visibility.PUBLIC);
        });
    }

    private Mono<Void> checkIfNeededToCreateProjectsWithContext(String workspaceId,
            String userName, Set<String> projectNames) {

        return Mono.fromRunnable(() -> checkIfNeededToCreateProjects(projectNames, userName, workspaceId))
                .publishOn(Schedulers.boundedElastic())
                .then();
    }

    private List<Project> getAllProjectsByName(String workspaceId,
            Set<String> projectNames) {
        return template.inTransaction(READ_ONLY, handle -> {

            var projectDAO = handle.attach(ProjectDAO.class);

            return projectDAO.findByNames(workspaceId, projectNames);
        });
    }

    private void checkIfNeededToCreateProjects(Set<String> projectNames,
            String userName, String workspaceId) {
        projectNames.forEach(ProjectServiceImpl::validateProjectNameLength);

        Map<String, Project> projectsPerLowerCaseName = ProjectService.groupByName(
                getAllProjectsByName(workspaceId, projectNames));

        template.inTransaction(WRITE, handle -> {

            var projectDAO = handle.attach(ProjectDAO.class);

            projectNames
                    .stream()
                    .filter(projectName -> !projectsPerLowerCaseName.containsKey(projectName))
                    .forEach(projectName -> {
                        UUID projectId = idGenerator.generateId();
                        var newProject = Project.builder()
                                .name(projectName)
                                .visibility(Visibility.PRIVATE)
                                .id(projectId)
                                .createdBy(userName)
                                .lastUpdatedBy(userName)
                                .build();

                        try {
                            projectDAO.save(workspaceId, newProject);
                        } catch (UnableToExecuteStatementException e) {
                            if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                                log.warn("Project {} already exists", projectName);
                            } else {
                                throw e;
                            }
                        }
                    });

            return null;
        });
    }

    @Override
    public UUID validateProjectIdentifier(UUID projectId, String projectName, String workspaceId) {
        // Verify project visibility
        if (projectId != null) {
            return get(projectId).id();
        }

        // If the project name is provided, find the project by name, then verify visibility so that
        // public (unauthenticated) requests cannot reach non-public projects by name.
        return findByNames(workspaceId, List.of(projectName))
                .stream()
                .findFirst()
                .flatMap(project -> verifyVisibility(project, requestContext.get().getVisibility()))
                .orElseThrow(() -> ErrorUtils.failWithNotFoundName("Project", projectName))
                .id();
    }
}
