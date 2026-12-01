package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.domain.FreeFormSqlAccount;
import com.comet.opik.domain.FreeFormSqlQueryService;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Starts a public analytics-queries query under the endpoint's rate limit. Split out of
 * {@link AnalyticsQueriesPublicResource} so the rate limit is charged inside the concurrency slot, not before it: on
 * the resource method the interceptor would run first, and a call rejected for want of a slot would still spend the
 * workspace's rate budget.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AnalyticsQueriesPublicRunner {

    private final @NonNull FreeFormSqlQueryService freeFormSqlQueryService;

    @RateLimited(value = "analyticsQueries:{workspaceId}", shouldAffectWorkspaceLimit = false, shouldAffectUserGeneralLimit = false)
    public CompletableFuture<AnalyticsQueryResponse> executeQuery(@NonNull String workspaceId, @Nullable UUID projectId,
            @NonNull String query) {
        return freeFormSqlQueryService.executeQuery(FreeFormSqlAccount.EXTENDED, workspaceId, projectId, query);
    }
}
