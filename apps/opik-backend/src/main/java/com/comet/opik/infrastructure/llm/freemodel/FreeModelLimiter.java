package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.infrastructure.auth.FreeModelWorkspaces;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
import com.comet.opik.infrastructure.ratelimit.RateLimitService;
import com.comet.opik.utils.JsonUtils;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;

/**
 * Limits the tokens an organization can send to the free model, as every organization shares its provider key. Tokens
 * are estimated from the length of the request, without the images of a judge's, and counted once per call: a call that
 * fails still counts, and so does each delivery of a judge's message.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FreeModelLimiter {

    private static final int CHARS_PER_TOKEN = 4;
    /**
     * Carries the limit, because a bucket keeps the limit it was created with for as long as it's used: a new limit,
     * from the configuration or from another plan, starts a new bucket.
     */
    private static final String DAILY_BUCKET = "free_model_daily_tokens:%s:%s";

    private final @NonNull @Config("freeModel") FreeModelConfig config;
    private final @NonNull FreeModelWorkspaces workspaces;
    private final @NonNull RateLimitService rateLimitService;

    /**
     * Finds out the organization with the credentials in the context, when a daily limit needs it. Counting happens
     * where there are none, and reads what this remembered.
     */
    public Mono<Void> resolveOrganization(@NonNull String model, @NonNull String workspaceId) {
        return FreeModelConfig.FREE_MODEL.equals(model) && config.hasDailyLimit()
                ? workspaces.organizationId(workspaceId).then()
                : Mono.empty();
    }

    /** Counts a judge's request, or throws {@link ProviderRequestRefusedException} when it's over a limit. */
    public void acquire(@NonNull String model, @NonNull ChatRequest request, @NonNull String workspaceId) {
        if (isLimited(model)) {
            acquire(request.messages().stream().mapToLong(this::textLength).sum(), workspaceId);
        }
    }

    /** Counts a chat completion, or throws {@link ProviderRequestRefusedException} when it's over a limit. */
    public void acquire(@NonNull ChatCompletionRequest request, @NonNull String workspaceId) {
        if (isLimited(request.model())) {
            // The whole request, since its tools and response format reach the model too.
            acquire(JsonUtils.getSerializedLength(JsonUtils.valueToTree(request)), workspaceId);
        }
    }

    private boolean isLimited(String model) {
        return FreeModelConfig.FREE_MODEL.equals(model) && (config.getMaxTokensPerCall() > 0 || config.hasDailyLimit());
    }

    private void acquire(long length, String workspaceId) {
        long tokens = length / CHARS_PER_TOKEN + 1;
        if (config.getMaxTokensPerCall() > 0 && tokens > config.getMaxTokensPerCall()) {
            throw refused(Reason.FREE_MODEL_REQUEST_TOO_LARGE, tokens, workspaceId);
        }
        if (config.hasDailyLimit() && isDailyLimitExceeded(tokens, workspaceId)) {
            throw refused(Reason.FREE_MODEL_DAILY_LIMIT, tokens, workspaceId);
        }
    }

    private boolean isDailyLimitExceeded(long tokens, String workspaceId) {
        var owner = workspaces.organizationId(workspaceId).defaultIfEmpty(workspaceId).block();
        if (config.getUnlimitedOrganizations().contains(owner)) {
            return false;
        }
        long dailyTokens = workspaces.isFreePlan(workspaceId)
                ? config.getDailyTokensFreePlan()
                : config.getDailyTokensPaidPlan();
        if (dailyTokens == 0) {
            return false;
        }
        var bucket = DAILY_BUCKET.formatted(dailyTokens, owner);
        var limit = new LimitConfig(bucket, bucket, dailyTokens, Duration.ofDays(1).toSeconds(), null);
        // The rate limiter fails, and so lets the request through, when asked for more than its limit.
        return tokens > dailyTokens
                || Boolean.TRUE.equals(rateLimitService.isLimitExceeded(tokens, bucket, limit).block());
    }

    private long textLength(ChatMessage message) {
        return switch (message) {
            case SystemMessage system -> system.text().length();
            case UserMessage user -> user.contents().stream()
                    .filter(TextContent.class::isInstance)
                    .mapToLong(content -> ((TextContent) content).text().length())
                    .sum();
            case AiMessage ai -> StringUtils.length(ai.text());
            case ToolExecutionResultMessage toolResult -> StringUtils.length(toolResult.text());
            default -> 0;
        };
    }

    private ProviderRequestRefusedException refused(Reason reason, long tokens, String workspaceId) {
        log.debug("Refused a free model request, reason '{}', estimated tokens '{}', workspaceId '{}'", reason, tokens,
                workspaceId);
        return new ProviderRequestRefusedException(reason);
    }
}
