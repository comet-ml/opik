package com.comet.opik.domain;

import lombok.Builder;

/** What a project's recent data says about which evaluation starters fit it. Counts only, no trace content. */
@Builder(toBuilder = true)
record EvaluationStarterSignals(
        long traces,
        long errorTraces,
        long multiTurnThreads,
        long toolSpans,
        long failedToolSpans,
        long llmSpans,
        long models,
        long openIssues) {
}
