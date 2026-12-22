package com.comet.opik.domain;

import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import com.comet.opik.utils.ClickHouseDateTimeFormat;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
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

    /** The account widget queries run as; a save checks against the same one. */
    static final FreeFormSqlAccount ACCOUNT = FreeFormSqlAccount.EXTENDED;

    // The placeholders Ollie writes into a pinned query for the dashboard date range.
    static final String WINDOW_START_PLACEHOLDER = "{{window_start}}";
    static final String WINDOW_END_PLACEHOLDER = "{{window_end}}";

    private final @NonNull FreeFormSqlQueryService freeFormSqlQueryService;

    @RateLimited(value = "dashboardWidgetQueries:{workspaceId}", shouldAffectWorkspaceLimit = false, shouldAffectUserGeneralLimit = false)
    public CompletableFuture<AnalyticsQueryResponse> executeQuery(@NonNull String workspaceId, @Nullable UUID projectId,
            @NonNull String query) {
        return freeFormSqlQueryService.executeQuery(ACCOUNT, workspaceId, projectId, query);
    }

    /**
     * Substitutes the date range into the dashboard saved query. The caller's input is safe here because it
     * arrives as a parsed {@link Instant} and the text spliced in is formatted by the server, digits and separators
     * only; the {@code toDateTime64} wrapper only gives the value the {@code DateTime64(9)} type the placeholders stand
     * for.
     */
    static String bindWindow(String sql, Instant start, Instant end) {
        return sql.replace(WINDOW_START_PLACEHOLDER, dateTimeExpression(start))
                .replace(WINDOW_END_PLACEHOLDER, dateTimeExpression(end));
    }

    private static String dateTimeExpression(Instant instant) {
        return "toDateTime64('%s', 9, 'UTC')".formatted(ClickHouseDateTimeFormat.formatNanos(instant));
    }
}
