package com.comet.opik.domain.evaluators;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.utils.RetryUtils;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import static com.comet.opik.infrastructure.metrics.ErrorMetricsResolver.ERROR_TYPE_KEY;
import static com.comet.opik.infrastructure.metrics.ErrorMetricsResolver.WORKSPACE_ID_KEY;
import static com.comet.opik.infrastructure.metrics.ErrorMetricsResolver.WORKSPACE_NAME_KEY;
import static com.comet.opik.infrastructure.metrics.ErrorMetricsResolver.errorType;

@Singleton
@Slf4j
public class JudgeScoreVersionService {

    private static final AttributeKey<String> RESULT_KEY = AttributeKey.stringKey("result");

    private final JudgeScoreVersionDAO dao;
    private final OpikConfiguration opikConfiguration;
    private final LongCounter rows;

    @Inject
    public JudgeScoreVersionService(@NonNull JudgeScoreVersionDAO dao, @NonNull OpikConfiguration opikConfiguration) {
        this.dao = dao;
        this.opikConfiguration = opikConfiguration;
        this.rows = GlobalOpenTelemetry.getMeter("online_scoring")
                .counterBuilder("online_scoring_judge_score_versions_total")
                .setDescription("Scores of a judge version saved, or given up on, by result, error type and workspace")
                .build();
    }

    /**
     * Called once the visible scores are stored. The two tables share no transaction, so a failed insert is repeated
     * here, which only replaces the same rows, and then given up: failing the message would run the judge again, which
     * costs another LLM call and can change the score users already see.
     */
    public Mono<Void> save(@NonNull JudgeAnswer answer) {
        var config = opikConfiguration.getJudgeAlignment();
        if (answer.ruleVersion() == null || answer.scores().isEmpty() || !config.isEnabled(answer.workspaceId())) {
            return Mono.empty();
        }
        var backoff = config.getInsertBackoff().toJavaDuration();
        return dao.insert(answer)
                .retryWhen(RetryUtils.handleClickHouseErrors(config.getInsertRetries(), backoff,
                        backoff.multipliedBy(1L << config.getInsertRetries())))
                .doOnSuccess(_ -> count(answer, Attributes.of(RESULT_KEY, "success")))
                .onErrorResume(error -> {
                    count(answer, Attributes.of(RESULT_KEY, "error", ERROR_TYPE_KEY, errorType(error)));
                    log.error(
                            "Failed to save the scores of judge '{}' version '{}' for trace '{}', workspace '{}': '{}'",
                            answer.ruleId(), answer.ruleVersion(), answer.traceId(),
                            answer.workspaceId(), error.getClass().getSimpleName());
                    return Mono.empty();
                })
                .then();
    }

    private void count(JudgeAnswer answer, Attributes outcome) {
        rows.add(answer.scores().size(), outcome.toBuilder()
                .put(WORKSPACE_ID_KEY, answer.workspaceId())
                .put(WORKSPACE_NAME_KEY, answer.workspaceName())
                .build());
    }
}
