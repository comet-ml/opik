package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * @param listMaxExecutionTime ClickHouse's {@code max_execution_time} for the optimizations list query, in whole
 *        seconds. Zero sends no limit, so the one of the ClickHouse user or server applies; a limit sent replaces it.
 *        At most 4 minutes: a longer query outlives the progress headers the r2dbc driver can take
 *        ({@code databaseAnalytics.httpHeadersProgressIntervalMs}).
 */
@Builder(toBuilder = true)
public record OptimizationsConfig(
        @NotNull @MinDuration(value = 0, unit = TimeUnit.SECONDS) @MaxDuration(value = 4, unit = TimeUnit.MINUTES) Duration listMaxExecutionTime) {

    @JsonIgnore
    @AssertTrue(message = "optimizations.listMaxExecutionTime must be whole seconds") public boolean isListMaxExecutionTimeWholeSeconds() {
        return listMaxExecutionTime == null || listMaxExecutionTime.toMilliseconds() % 1000 == 0;
    }

    /** Empty at zero: ClickHouse reads an explicit 0 as unlimited, which would lift the limit set on its side. */
    public Optional<Long> listMaxExecutionSeconds() {
        return Optional.of(listMaxExecutionTime.toSeconds()).filter(seconds -> seconds > 0);
    }
}
