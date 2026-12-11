package com.comet.opik.domain;

import com.comet.opik.api.DashboardSavedQuery;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.google.common.base.Throwables;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(DashboardSavedQueryServiceImpl.class)
public interface DashboardSavedQueryService {

    /**
     * Stores {@code query} after the checks a widget run applies before executing it, so SQL a run would reject is
     * refused with the same 400 and message instead of being stored.
     */
    DashboardSavedQuery create(DashboardSavedQuery query);

    /**
     * {@link #create}, with the checks run in one of the workspace's public concurrent-query slots and charged to the
     * analytics-queries rate limit once they have one, as for a public run: they query ClickHouse as the EXTENDED
     * user, like a run. Ollie's internal save uses {@link #create} and is not counted, like the rest of its chart
     * authoring.
     */
    DashboardSavedQuery createInWorkspaceSlot(DashboardSavedQuery query);

    Optional<DashboardSavedQuery> findById(UUID id);

    /** Which of {@code ids} are dashboard saved queries of the caller's workspace. */
    Set<UUID> findExistingIds(Set<UUID> ids);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class DashboardSavedQueryServiceImpl implements DashboardSavedQueryService {

    private final @NonNull TransactionTemplate template;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull FreeFormSqlQueryService freeFormSqlQueryService;
    private final @NonNull FreeFormSqlConcurrencyLimiter concurrencyLimiter;
    private final @NonNull DashboardSavedQueryChecker checker;

    @Override
    public DashboardSavedQuery create(@NonNull DashboardSavedQuery query) {
        return create(query, false);
    }

    @Override
    public DashboardSavedQuery createInWorkspaceSlot(@NonNull DashboardSavedQuery query) {
        return create(query, true);
    }

    private DashboardSavedQuery create(DashboardSavedQuery query, boolean inWorkspaceSlot) {
        String workspaceId = requestContext.get().getWorkspaceId();
        validate(workspaceId, query, inWorkspaceSlot);
        var saved = query.toBuilder()
                .id(idGenerator.generateId())
                .createdBy(requestContext.get().getUserName())
                .build();

        return template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DashboardSavedQueryDAO.class);
            dao.save(saved, workspaceId);
            log.info("Created dashboard saved query '{}' in workspace '{}', project '{}'", saved.id(),
                    workspaceId,
                    saved.projectId() == null ? "all" : saved.projectId());
            return dao.findById(saved.id(), workspaceId).orElseThrow();
        });
    }

    /**
     * Checks the query as a widget run would: the EXTENDED account, its project, and the date range placeholders
     * bound. ClickHouse folds constants while checking, so the range must not be empty, as no run's is: an empty one
     * fails window arithmetic such as a division by its width.
     */
    private void validate(String workspaceId, DashboardSavedQuery query, boolean inWorkspaceSlot) {
        String sql = DashboardWidgetQueryRunner.bindWindow(query.sql(), Instant.EPOCH,
                Instant.EPOCH.plus(30, ChronoUnit.DAYS));
        try {
            (inWorkspaceSlot
                    ? concurrencyLimiter.run(workspaceId, FreeFormSqlConcurrencyLimiter.Pool.PUBLIC,
                            () -> checker.validate(workspaceId, query.projectId(), sql))
                    : freeFormSqlQueryService.validate(DashboardWidgetQueryRunner.ACCOUNT, workspaceId,
                            query.projectId(),
                            sql))
                    .join();
        } catch (CompletionException e) {
            // Unwrap so the mapped WebApplicationException, and its HTTP status, reaches the JAX-RS handling.
            Throwables.throwIfUnchecked(e.getCause());
            throw e;
        }
    }

    @Override
    public Optional<DashboardSavedQuery> findById(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(DashboardSavedQueryDAO.class).findById(id, workspaceId));
    }

    @Override
    public Set<UUID> findExistingIds(@NonNull Set<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        String workspaceId = requestContext.get().getWorkspaceId();
        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(DashboardSavedQueryDAO.class).findExistingIds(ids, workspaceId));
    }
}
