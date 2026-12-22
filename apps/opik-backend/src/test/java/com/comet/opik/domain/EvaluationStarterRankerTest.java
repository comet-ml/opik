package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.domain.EvaluationStarterRanker.Ranked;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluationStarterRankerTest {

    private static long count() {
        return RandomUtils.secure().randomLong(2, 1_000);
    }

    private static Ranked ranked(EvaluationStarter starter, String reason) {
        return Ranked.builder().starter(starter).reason(reason).build();
    }

    @Test
    void rankWhenNoSignalReturnsNothing() {
        // A single model and no failed tool call are not signals on their own.
        var signals = EvaluationStarterSignals.builder().traces(count()).models(1).failedToolSpans(count()).build();

        assertThat(EvaluationStarterRanker.rank(signals)).isEmpty();
    }

    @Test
    void rankWhenEverySignalOrdersFailuresFirst() {
        long errorTraces = count();
        long openIssues = count();
        long toolSpans = count();
        long failedToolSpans = count();
        long threads = count();
        long models = count();
        var signals = EvaluationStarterSignals.builder()
                .traces(count())
                .errorTraces(errorTraces)
                .openIssues(openIssues)
                .toolSpans(toolSpans)
                .failedToolSpans(failedToolSpans)
                .multiTurnThreads(threads)
                .llmSpans(count())
                .models(models)
                .build();

        var actualRanked = EvaluationStarterRanker.rank(signals);

        assertThat(actualRanked).containsExactly(
                ranked(EvaluationStarter.FIND_AND_FIX,
                        "%d traces ended with an error, %d open Diagnostics issues".formatted(errorTraces,
                                openIssues)),
                ranked(EvaluationStarter.RIGHT_TOOLS,
                        "%d tool calls, %d of them failed".formatted(toolSpans, failedToolSpans)),
                ranked(EvaluationStarter.REMEMBERS, "%d conversations with several turns".formatted(threads)),
                ranked(EvaluationStarter.FOLLOWS_PROMPT, "Checks the rules in your system prompt"),
                ranked(EvaluationStarter.COMPARE_MODELS, "%d models in use".formatted(models)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void rankWhenOneSignalReturnsItsStarter(String name, EvaluationStarterSignals signals, Ranked expectedRanked) {
        assertThat(EvaluationStarterRanker.rank(signals)).containsExactly(expectedRanked);
    }

    static Stream<Arguments> rankWhenOneSignalReturnsItsStarter() {
        long count = count();
        return Stream.of(
                Arguments.of("error traces only",
                        EvaluationStarterSignals.builder().errorTraces(count).build(),
                        ranked(EvaluationStarter.FIND_AND_FIX, "%d traces ended with an error".formatted(count))),
                Arguments.of("open issues only",
                        EvaluationStarterSignals.builder().openIssues(count).build(),
                        ranked(EvaluationStarter.FIND_AND_FIX, "%d open Diagnostics issues".formatted(count))),
                Arguments.of("tool calls, none failed",
                        EvaluationStarterSignals.builder().toolSpans(count).build(),
                        ranked(EvaluationStarter.RIGHT_TOOLS, "%d tool calls".formatted(count))),
                Arguments.of("several models",
                        EvaluationStarterSignals.builder().models(count).build(),
                        ranked(EvaluationStarter.COMPARE_MODELS, "%d models in use".formatted(count))));
    }

    @Test
    void rankReturnsAnImmutableList() {
        List<Ranked> actualRanked = EvaluationStarterRanker
                .rank(EvaluationStarterSignals.builder().llmSpans(count()).build());

        assertThat(actualRanked).isUnmodifiable();
    }
}
