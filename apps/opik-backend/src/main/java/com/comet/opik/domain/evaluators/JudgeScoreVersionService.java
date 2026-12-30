package com.comet.opik.domain.evaluators;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.utils.RetryUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.time.Duration;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
public class JudgeScoreVersionService {

    private static final int INSERT_RETRIES = 3;
    private static final Duration INSERT_MIN_BACKOFF = Duration.ofMillis(500);
    private static final Duration INSERT_MAX_BACKOFF = Duration.ofSeconds(5);

    private final @NonNull JudgeScoreVersionDAO dao;
    private final @NonNull OpikConfiguration opikConfiguration;

    /**
     * Called once the visible scores are stored. The two tables share no transaction, so a failed insert is repeated
     * here, which only replaces the same rows, and then given up: failing the message would run the judge again, which
     * costs another LLM call and can change the score users already see.
     */
    public Mono<Void> save(@NonNull JudgeAnswer answer) {
        if (answer.ruleVersion() == null || answer.scores().isEmpty()
                || !opikConfiguration.getJudgeAlignment().isEnabled(answer.workspaceId())) {
            return Mono.empty();
        }
        return dao.insert(answer)
                .retryWhen(RetryUtils.handleClickHouseErrors(INSERT_RETRIES, INSERT_MIN_BACKOFF, INSERT_MAX_BACKOFF))
                .onErrorResume(error -> {
                    log.error("Failed to save the scores of judge '{}' version '{}' for {} '{}', workspace '{}': '{}'",
                            answer.ruleId(), answer.ruleVersion(), answer.entityType().getType(), answer.entityId(),
                            answer.workspaceId(), error.getClass().getSimpleName());
                    return Mono.empty();
                })
                .then();
    }
}
