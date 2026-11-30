package com.comet.opik.domain;

import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Starts a dashboard or Insights Views widget query under the widget rate limit. Called inside the concurrency slot
 * ({@link DashboardWidgetQueryService}), so a call rejected for want of a slot does not spend the workspace's rate
 * budget, as it would with the limit on the resource methods.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class DashboardWidgetQueryRunner {

    private final @NonNull FreeFormSqlQueryService freeFormSqlQueryService;

    @RateLimited(value = "dashboardWidgetQueries:{workspaceId}", shouldAffectWorkspaceLimit = false, shouldAffectUserGeneralLimit = false)
    public CompletableFuture<AnalyticsQueryResponse> executeQuery(@NonNull String workspaceId, @Nullable UUID projectId,
            @NonNull String query) {
        return freeFormSqlQueryService.executeQuery(FreeFormSqlAccount.EXTENDED, workspaceId, projectId, query);
    }
}
