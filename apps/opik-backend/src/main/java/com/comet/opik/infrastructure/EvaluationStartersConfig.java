package com.comet.opik.infrastructure;

import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.concurrent.TimeUnit;

/**
 * Evaluation starters. Defaults live in {@code config.yml}.
 *
 * @param minTraces    traces a project needs before starters are built from its traces; below it cases come from
 *                     the code
 * @param signalWindow how far back traces and spans are counted to decide which starters to suggest
 * @param maxSuggested starters suggested first; the rest are offered on request
 * @param triggerUrl   Platform endpoint that starts a build on the Ollie pod
 * @param buildTimeout how long a build may stay in progress before it reads as failed
 * @param maxCases     cases a build, or a client that picks the traces itself, may propose
 */
@Builder(toBuilder = true)
public record EvaluationStartersConfig(
        @Min(1) @Max(10_000) int minTraces,
        @NotNull @MinDuration(value = 1, unit = TimeUnit.HOURS) //
        @MaxDuration(value = 90, unit = TimeUnit.DAYS) Duration signalWindow,
        @Min(1) @Max(9) int maxSuggested,
        @NotBlank String triggerUrl,
        @NotNull @MinDuration(value = 1, unit = TimeUnit.MINUTES) //
        @MaxDuration(value = 2, unit = TimeUnit.HOURS) Duration buildTimeout,
        @Min(1) @Max(100) int maxCases) {
}
