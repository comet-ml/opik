package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.infrastructure.auth.CacheService;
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
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.stream.Stream;

/**
 * Limits the tokens a workspace can send to the free model, as every workspace shares its provider key. Tokens are
 * estimated from the length of the text, before the call. Media isn't counted.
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
    private final @NonNull CacheService cacheService;
    private final @NonNull RateLimitService rateLimitService;

    /** Counts a judge's request, or throws {@link ProviderRequestRefusedException} when it's over a limit. */
    public void acquire(@NonNull String model, @NonNull ChatRequest request, @NonNull String workspaceId) {
        if (FreeModelConfig.FREE_MODEL.equals(model)) {
            acquire(request.messages().stream().mapToLong(this::textLength).sum(), workspaceId);
        }
    }

    /** Counts a chat completion, or throws {@link ProviderRequestRefusedException} when it's over a limit. */
    public void acquire(@NonNull ChatCompletionRequest request, @NonNull String workspaceId) {
        if (FreeModelConfig.FREE_MODEL.equals(request.model())) {
            // A message's content is a string, or a list of parts whose text is under "text".
            var messages = JsonUtils.valueToTree(request.messages());
            acquire(Stream.of("content", "text")
                    .flatMap(field -> messages.findValuesAsText(field).stream())
                    .mapToLong(String::length)
                    .sum(), workspaceId);
        }
    }

    private void acquire(long textLength, String workspaceId) {
        long tokens = textLength / CHARS_PER_TOKEN + 1;
        if (config.getMaxTokensPerCall() > 0 && tokens > config.getMaxTokensPerCall()) {
            throw refused(Reason.FREE_MODEL_REQUEST_TOO_LARGE, tokens, workspaceId);
        }
        if (config.getDailyTokensFreePlan() <= 0 && config.getDailyTokensPaidPlan() <= 0) {
            return;
        }
        long dailyTokens = cacheService.isFreePlan(workspaceId)
                ? config.getDailyTokensFreePlan()
                : config.getDailyTokensPaidPlan();
        // The limiter fails, and so lets the request through, when asked for more than its limit.
        if (dailyTokens > 0 && (tokens > dailyTokens || isDailyLimitExceeded(tokens, dailyTokens, workspaceId))) {
            throw refused(Reason.FREE_MODEL_DAILY_LIMIT, tokens, workspaceId);
        }
    }

    private boolean isDailyLimitExceeded(long tokens, long dailyTokens, String workspaceId) {
        var bucket = DAILY_BUCKET.formatted(dailyTokens, workspaceId);
        var limit = new LimitConfig(bucket, bucket, dailyTokens, Duration.ofDays(1).toSeconds(), null);
        return Boolean.TRUE.equals(rateLimitService.isLimitExceeded(tokens, bucket, limit).block());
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
        log.info("Refused a free model request, reason '{}', estimated tokens '{}', workspaceId '{}'", reason, tokens,
                workspaceId);
        return new ProviderRequestRefusedException(reason);
    }
}
