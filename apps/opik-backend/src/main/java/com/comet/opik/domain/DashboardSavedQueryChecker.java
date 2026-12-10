package com.comet.opik.domain;

import com.comet.opik.infrastructure.ratelimit.RateLimited;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Checks a publicly saved query under the analytics-queries rate limit, which saves share with public runs. Called
 * inside the concurrency slot ({@link DashboardSavedQueryService}), so a save rejected for want of a slot does not
 * spend the workspace's rate budget, as it would with the limit on the resource method.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class DashboardSavedQueryChecker {

    private final @NonNull FreeFormSqlQueryService freeFormSqlQueryService;

    @RateLimited(value = "analyticsQueries:{workspaceId}", shouldAffectWorkspaceLimit = false, shouldAffectUserGeneralLimit = false)
    public CompletableFuture<Void> validate(@NonNull String workspaceId, @Nullable UUID projectId,
            @NonNull String sql) {
        return freeFormSqlQueryService.validate(DashboardWidgetQueryRunner.ACCOUNT, workspaceId, projectId, sql);
    }
}
