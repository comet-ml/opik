package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;

/**
 * Orders the starters a project's signals support, most pressing first. Failures lead, then what the traces show
 * the agent does; the system prompt starter fits any agent that calls a model. A starter with no signal is not
 * ranked: the caller offers it as one of the rest.
 */
@UtilityClass
class EvaluationStarterRanker {

    @Builder(toBuilder = true)
    record Ranked(@NonNull EvaluationStarter starter, @NonNull String reason) {
    }

    static List<Ranked> rank(@NonNull EvaluationStarterSignals signals) {
        List<Ranked> ranked = new ArrayList<>();
        if (signals.errorTraces() > 0 || signals.openIssues() > 0) {
            ranked.add(ranked(EvaluationStarter.FIND_AND_FIX, failureReason(signals)));
        }
        if (signals.toolSpans() > 0) {
            ranked.add(ranked(EvaluationStarter.RIGHT_TOOLS, signals.failedToolSpans() > 0
                    ? "%d tool calls, %d of them failed".formatted(signals.toolSpans(), signals.failedToolSpans())
                    : "%d tool calls".formatted(signals.toolSpans())));
        }
        if (signals.multiTurnThreads() > 0) {
            ranked.add(ranked(EvaluationStarter.REMEMBERS,
                    "%d conversations with several turns".formatted(signals.multiTurnThreads())));
        }
        if (signals.llmSpans() > 0) {
            ranked.add(ranked(EvaluationStarter.FOLLOWS_PROMPT, "Checks the rules in your system prompt"));
        }
        if (signals.models() > 1) {
            ranked.add(ranked(EvaluationStarter.COMPARE_MODELS, "%d models in use".formatted(signals.models())));
        }
        return List.copyOf(ranked);
    }

    private static String failureReason(EvaluationStarterSignals signals) {
        if (signals.errorTraces() > 0 && signals.openIssues() > 0) {
            return "%d traces ended with an error, %d open Diagnostics issues"
                    .formatted(signals.errorTraces(), signals.openIssues());
        }
        return signals.openIssues() > 0
                ? "%d open Diagnostics issues".formatted(signals.openIssues())
                : "%d traces ended with an error".formatted(signals.errorTraces());
    }

    private static Ranked ranked(EvaluationStarter starter, String reason) {
        return Ranked.builder().starter(starter).reason(reason).build();
    }
}
