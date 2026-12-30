package com.comet.opik.domain.evaluators;

import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.domain.EntityType;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.UUID;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;

/**
 * The scores one run of an LLM judge gave to a trace. Span and thread judges store none.
 *
 * @param ruleVersion the version of the judge that ran; null for test suite assertions, which have no saved judge, and
 *                    for messages queued by a release without versions
 */
@Builder
public record JudgeAnswer(
        @NonNull String workspaceId,
        @NonNull String userName,
        @NonNull UUID projectId,
        @NonNull UUID ruleId,
        @Nullable Integer ruleVersion,
        @NonNull EntityType entityType,
        @NonNull UUID entityId,
        @NonNull UUID traceId,
        @NonNull List<? extends FeedbackScoreItem> scores) {

    public static JudgeAnswer ofTrace(@NonNull TraceToScoreLlmAsJudge message,
            @NonNull List<FeedbackScoreBatchItem> scores) {
        var trace = message.trace();
        return JudgeAnswer.builder()
                .workspaceId(message.workspaceId())
                .userName(message.userName())
                .projectId(trace.projectId())
                .ruleId(message.ruleId())
                .ruleVersion(message.ruleVersion())
                .entityType(EntityType.TRACE)
                .entityId(trace.id())
                .traceId(trace.id())
                .scores(scores)
                .build();
    }
}
