package com.comet.opik.domain;

import com.comet.opik.api.Dashboard;
import com.comet.opik.api.Dashboard.DashboardPage;
import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardSeedKey;
import com.comet.opik.api.DashboardType;
import com.comet.opik.api.DashboardUpdate;
import com.comet.opik.api.PinnedInsightsViews;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.SortingFactoryDashboards;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(DashboardServiceImpl.class)
public interface DashboardService {

    int FIND_IDS_MAX_SIZE = 100;

    Dashboard create(Dashboard dashboard, DashboardScope scope);

    PinnedInsightsViews findPinned(UUID projectId, Set<UUID> ids);

    Dashboard findById(UUID id, DashboardScope scope);

    Dashboard findByName(String name, UUID projectId);

    DashboardPage find(int page, int size, String name, UUID projectId, Set<UUID> ids,
            List<SortingField> sortingFields, List<? extends Filter> filters, DashboardScope scope);

    Dashboard update(UUID id, DashboardUpdate dashboardUpdate, DashboardScope scope);

    void delete(UUID id, DashboardScope scope);

    void delete(Set<UUID> ids, DashboardScope scope);

    void deleteInsightsViewsByProjectIds(String workspaceId, Set<UUID> projectIds);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class DashboardServiceImpl implements DashboardService {

    private static final String DASHBOARD_NOT_FOUND = "Dashboard not found";
    private static final String DASHBOARD_ALREADY_EXISTS = "Dashboard already exists";

    private final @NonNull TransactionTemplate template;
    private final @NonNull TransactionTemplateAsync templateAsync;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull SortingFactoryDashboards sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull ProjectService projectService;
    private final @NonNull DashboardSavedQueryService dashboardSavedQueryService;
    private final @NonNull DashboardSeedTemplates seedTemplates;

    @Override
    public Dashboard create(@NonNull Dashboard dashboard, @NonNull DashboardScope scope) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        // Generate ID if not provided
        var dashboardId = dashboard.id() != null ? dashboard.id() : idGenerator.generateId();
        IdGenerator.validateVersion(dashboardId, "dashboard");
        validateWidgets(dashboard.config());

        final UUID resolvedProjectId;
        if (StringUtils.isNotBlank(dashboard.projectName()) && dashboard.projectId() == null) {
            var project = projectService.getOrCreate(workspaceId, dashboard.projectName(), userName);
            resolvedProjectId = project.id();
        } else {
            resolvedProjectId = dashboard.projectId();
        }

        projectService.validateProjectIdExists(resolvedProjectId, workspaceId);

        return template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardDAO.class);

            // Build the complete dashboard, forcing the provided scope
            var newDashboard = dashboard.toBuilder()
                    .id(dashboardId)
                    .projectId(resolvedProjectId)
                    .workspaceId(workspaceId)
                    .type(Optional.ofNullable(dashboard.type()).orElse(DashboardType.MULTI_PROJECT))
                    .scope(scope)
                    .createdBy(userName)
                    .lastUpdatedBy(userName)
                    .build();

            try {
                dao.save(newDashboard, workspaceId);
                log.info("Created dashboard with id '{}', name '{}', scope '{}' in workspace '{}'",
                        dashboardId, dashboard.name(), scope, workspaceId);
                return dao.findById(dashboardId, workspaceId, scope.getValue()).orElseThrow();
            } catch (UnableToExecuteStatementException e) {
                if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                    log.warn("Dashboard with id '{}' already exists in workspace '{}'", dashboardId, workspaceId);
                    throw new EntityAlreadyExistsException(new ErrorMessage(List.of(DASHBOARD_ALREADY_EXISTS)));
                } else {
                    throw e;
                }
            }
        });
    }

    @Override
    public PinnedInsightsViews findPinned(@NonNull UUID projectId, @NonNull Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();

        projectService.validateProjectIdExists(projectId, workspaceId);
        seedMissing(workspaceId, projectId);

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DashboardDAO.class);
            var pinned = ids.isEmpty()
                    ? List.<PinnedInsightsViews.View>of()
                    : dao.findProjectViewsByIds(workspaceId, projectId, DashboardScope.INSIGHTS.getValue(), ids);
            return new PinnedInsightsViews(pinned, dao.findSeeded(workspaceId, projectId));
        });
    }

    private void seedMissing(String workspaceId, UUID projectId) {
        var seededKeys = template.inTransaction(READ_ONLY,
                handle -> handle.attach(DashboardDAO.class).findSeedKeys(workspaceId, projectId));
        Arrays.stream(DashboardSeedKey.values())
                .filter(seedKey -> !seededKeys.contains(seedKey.getValue()))
                .forEach(seedKey -> seed(workspaceId, projectId, seedKey));
    }

    private void seed(String workspaceId, UUID projectId, DashboardSeedKey seedKey) {
        var dashboard = seedTemplates.get(seedKey).toBuilder()
                .id(idGenerator.generateId())
                .projectId(projectId)
                .workspaceId(workspaceId)
                .type(DashboardType.MULTI_PROJECT)
                .scope(DashboardScope.INSIGHTS)
                .createdBy(RequestContext.SYSTEM_USER)
                .lastUpdatedBy(RequestContext.SYSTEM_USER)
                .build();
        boolean seeded = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardDAO.class);
            if (dao.saveSeed(workspaceId, projectId, seedKey.getValue(), dashboard.id(),
                    RequestContext.SYSTEM_USER) == 0) {
                return false;
            }
            dao.save(dashboard, workspaceId);
            return true;
        });
        if (seeded) {
            log.info("Seeded dashboard '{}' with seed '{}' for project '{}' in workspace '{}'",
                    dashboard.id(), seedKey, projectId, workspaceId);
        }
    }

    @Override
    public Dashboard findById(@NonNull UUID id, @NonNull DashboardScope scope) {
        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Finding dashboard by id '{}' with scope '{}' in workspace '{}'", id, scope, workspaceId);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DashboardDAO.class);
            return dao.findById(id, workspaceId, scope.getValue())
                    .orElseThrow(() -> {
                        log.warn("Dashboard not found with id '{}' and scope '{}' in workspace '{}'",
                                id, scope, workspaceId);
                        return new NotFoundException(DASHBOARD_NOT_FOUND);
                    });
        });
    }

    @Override
    public Dashboard findByName(@NonNull String name, UUID projectId) {
        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Finding dashboard by name '{}' in workspace '{}', projectId '{}'", name, workspaceId, projectId);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DashboardDAO.class);

            return dao.findByName(workspaceId, name, projectId)
                    .or(() -> {
                        if (projectId == null) {
                            return Optional.empty();
                        }
                        return dao.findByName(workspaceId, name, null);
                    })
                    .orElseThrow(() -> {
                        log.info("Dashboard not found with name '{}' in workspace '{}'", name, workspaceId);
                        return new NotFoundException(DASHBOARD_NOT_FOUND);
                    });
        });
    }

    @Override
    public DashboardPage find(int page, int size, String name, UUID projectId, Set<UUID> ids,
            List<SortingField> sortingFields, List<? extends Filter> filters, @NonNull DashboardScope scope) {
        if (ids != null && ids.isEmpty()) {
            return DashboardPage.empty(page, sortingFactory.getSortableFields());
        }

        String workspaceId = requestContext.get().getWorkspaceId();
        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        log.info("Finding dashboards in workspace '{}', scope '{}', page '{}', size '{}', name '{}'",
                workspaceId, scope, page, size, name);

        String filtersSql = Optional.ofNullable(filters)
                .flatMap(f -> filterQueryBuilder.toAnalyticsDbFilters(f, FilterStrategy.DASHBOARD))
                .orElse(null);

        Map<String, Object> filterMapping = Optional.ofNullable(filters)
                .map(filterQueryBuilder::toStateSQLMapping)
                .orElse(Map.of());

        boolean insightsScope = scope == DashboardScope.INSIGHTS;

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DashboardDAO.class);

            String nameTerm = StringUtils.isNotBlank(name) ? name.trim() : null;
            int offset = (page - 1) * size;

            long total = dao.findCount(workspaceId, nameTerm, projectId, insightsScope, scope.getValue(), ids,
                    filtersSql, filterMapping);

            // Two-step fetch (OPIK-6482): order and paginate on id only, then load the page bodies and
            // re-order them in memory. This keeps the large JSON `config` column out of every sort
            // buffer, which otherwise triggers ER_OUT_OF_SORTMEMORY on the filesort.
            List<UUID> pageIds = dao.findPageIdsSorted(workspaceId, nameTerm, projectId, insightsScope,
                    scope.getValue(), ids, filtersSql, filterMapping, sortingFieldsSql, size, offset);

            List<Dashboard> dashboards;
            if (pageIds.isEmpty()) {
                dashboards = List.of();
            } else {
                Map<UUID, Dashboard> byId = dao.findByIds(pageIds, workspaceId).stream()
                        .collect(Collectors.toMap(Dashboard::id, Function.identity()));
                dashboards = pageIds.stream().map(byId::get).toList();
            }

            log.info("Found '{}' dashboards with scope '{}' in workspace '{}'", total, scope, workspaceId);
            return DashboardPage.builder()
                    .content(dashboards)
                    .page(page)
                    .size(dashboards.size())
                    .total(total)
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        });
    }

    @Override
    public Dashboard update(@NonNull UUID id, @NonNull DashboardUpdate dashboardUpdate,
            @NonNull DashboardScope scope) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        log.info("Updating dashboard with id '{}' and scope '{}' in workspace '{}'", id, scope, workspaceId);

        if (dashboardUpdate.config() != null) {
            validateWidgets(dashboardUpdate.config());
        }

        return template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardDAO.class);

            int result = dao.update(workspaceId, id, dashboardUpdate, userName, scope.getValue());

            if (result == 0) {
                log.warn("Dashboard not found with id '{}' and scope '{}' in workspace '{}'",
                        id, scope, workspaceId);
                throw new NotFoundException(DASHBOARD_NOT_FOUND);
            }

            log.info("Updated dashboard with id '{}' and scope '{}' in workspace '{}'", id, scope, workspaceId);

            return dao.findById(id, workspaceId, scope.getValue()).orElseThrow();
        });
    }

    @Override
    public void delete(@NonNull UUID id, @NonNull DashboardScope scope) {
        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Deleting dashboard with id '{}' and scope '{}' in workspace '{}'", id, scope, workspaceId);

        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardDAO.class);

            int result = dao.delete(id, workspaceId, scope.getValue());

            if (result == 0) {
                log.info("Dashboard with id '{}' and scope '{}' not found in workspace '{}', nothing to delete",
                        id, scope, workspaceId);
            } else {
                log.info("Deleted dashboard with id '{}' and scope '{}' in workspace '{}'", id, scope, workspaceId);
            }

            return null;
        });
    }

    @Override
    public void delete(@NonNull Set<UUID> ids, @NonNull DashboardScope scope) {
        if (ids.isEmpty()) {
            log.info("Dashboard ids list is empty, returning");
            return;
        }

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Deleting dashboards by ids, count '{}', scope '{}' in workspace '{}'",
                ids.size(), scope, workspaceId);

        template.inTransaction(WRITE, handle -> {
            handle.attach(DashboardDAO.class).delete(ids, workspaceId, scope.getValue());
            return null;
        });

        log.info("Deleted dashboards by ids, count '{}', scope '{}' in workspace '{}'",
                ids.size(), scope, workspaceId);
    }

    @Override
    public void deleteInsightsViewsByProjectIds(@NonNull String workspaceId, @NonNull Set<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return;
        }
        int deleted = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardDAO.class);
            dao.deleteSeedsByProjectIds(workspaceId, projectIds);
            return dao.deleteByProjectIds(workspaceId, DashboardScope.INSIGHTS.getValue(), projectIds);
        });
        if (deleted > 0) {
            log.info("Deleted the insights views of deleted projects, workspace '{}', views '{}'", workspaceId,
                    deleted);
        }
    }

    private void validateWidgets(JsonNode config) {
        var errors = new ArrayList<>(OllieChartWidgets.validate(config));
        errors.addAll(ViewWidgets.validate(config));
        var queryIds = OllieChartWidgets.queryIds(config);
        var existing = dashboardSavedQueryService.findExistingIds(queryIds);
        queryIds.stream()
                .filter(queryId -> !existing.contains(queryId))
                .forEach(queryId -> errors.add("Dashboard saved query '%s' not found".formatted(queryId)));
        if (!errors.isEmpty()) {
            throw new ClientErrorException(Response.status(422).entity(new ErrorMessage(errors)).build());
        }
    }
}
