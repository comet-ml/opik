package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.infrastructure.auth.CacheService;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
import com.comet.opik.infrastructure.ratelimit.RateLimitService;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FreeModelLimiterTest {

    private static final int MAX_TOKENS_PER_CALL = 100;
    private static final long FREE_PLAN_TOKENS = 500;
    private static final long PAID_PLAN_TOKENS = 1_000;
    /** 75 tokens of text, and an image that would be over the limit for one call if it were counted. */
    private static final long REQUEST_TOKENS = 76;
    private static final String TEXT = RandomStringUtils.secure().nextAlphanumeric(150);
    private static final String IMAGE = "data:image/png;base64," + RandomStringUtils.secure().nextAlphanumeric(5_000);

    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final FreeModelConfig config = new FreeModelConfig();

    @Mock
    private CacheService cacheService;
    @Mock
    private RateLimitService rateLimitService;

    private FreeModelLimiter limiter;

    @BeforeEach
    void setUp() {
        config.setMaxTokensPerCall(MAX_TOKENS_PER_CALL);
        config.setDailyTokensFreePlan(FREE_PLAN_TOKENS);
        config.setDailyTokensPaidPlan(PAID_PLAN_TOKENS);
        limiter = new FreeModelLimiter(config, cacheService, rateLimitService);
    }

    @ParameterizedTest
    @CsvSource({"true, 500, false", "true, 500, true", "false, 1000, false", "false, 1000, true"})
    void acquireCountsAgainstTheLimitOfTheWorkspacePlan(boolean freePlan, long expectedLimit, boolean exceeded) {
        when(cacheService.isFreePlan(workspaceId)).thenReturn(freePlan);
        var bucket = "free_model_daily_tokens:%s:%s".formatted(expectedLimit, workspaceId);
        when(rateLimitService.isLimitExceeded(REQUEST_TOKENS, bucket,
                new LimitConfig(bucket, bucket, expectedLimit, 86_400, null))).thenReturn(Mono.just(exceeded));

        if (exceeded) {
            assertRefused(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, judgeRequest(), workspaceId),
                    Reason.FREE_MODEL_DAILY_LIMIT);
            assertRefused(() -> limiter.acquire(chatRequest(), workspaceId), Reason.FREE_MODEL_DAILY_LIMIT);
        } else {
            assertThatCode(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, judgeRequest(), workspaceId))
                    .doesNotThrowAnyException();
            assertThatCode(() -> limiter.acquire(chatRequest(), workspaceId)).doesNotThrowAnyException();
        }
    }

    static Stream<Arguments> acquireRefusesWithoutCounting() {
        return Stream.of(
                arguments("one call over its limit", (Consumer<FreeModelConfig>) config -> config
                        .setMaxTokensPerCall(REQUEST_TOKENS - 1), Reason.FREE_MODEL_REQUEST_TOO_LARGE),
                arguments("one call over the whole daily limit", (Consumer<FreeModelConfig>) config -> config
                        .setDailyTokensPaidPlan(REQUEST_TOKENS - 1), Reason.FREE_MODEL_DAILY_LIMIT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void acquireRefusesWithoutCounting(String name, Consumer<FreeModelConfig> change, Reason expected) {
        change.accept(config);

        assertRefused(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, judgeRequest(), workspaceId), expected);
        assertRefused(() -> limiter.acquire(chatRequest(), workspaceId), expected);
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void acquireAcceptsACallOfExactlyTheLimitAndSkipsTheDailyLimitsThatAreOff() {
        config.setMaxTokensPerCall(REQUEST_TOKENS);
        config.setDailyTokensFreePlan(0);
        config.setDailyTokensPaidPlan(0);

        assertThatCode(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, judgeRequest(), workspaceId))
                .doesNotThrowAnyException();
        verifyNoInteractions(cacheService, rateLimitService);
    }

    @Test
    void acquireIgnoresOtherModels() {
        config.setMaxTokensPerCall(1);

        assertThatCode(() -> limiter.acquire("gpt-6-luna", judgeRequest(), workspaceId)).doesNotThrowAnyException();
        assertThatCode(() -> limiter.acquire(ChatCompletionRequest.builder().from(chatRequest())
                .model("gpt-6-luna").build(), workspaceId)).doesNotThrowAnyException();
        verifyNoInteractions(cacheService, rateLimitService);
    }

    private void assertRefused(Runnable acquire, Reason reason) {
        assertThatThrownBy(acquire::run)
                .isExactlyInstanceOf(ProviderRequestRefusedException.class)
                .hasMessage(reason.getMessage());
    }

    private ChatRequest judgeRequest() {
        return ChatRequest.builder()
                .messages(SystemMessage.from(TEXT),
                        UserMessage.from(TextContent.from(TEXT), ImageContent.from(IMAGE)))
                .build();
    }

    private ChatCompletionRequest chatRequest() {
        return ChatCompletionRequest.builder()
                .model(FreeModelConfig.FREE_MODEL)
                .messages(dev.langchain4j.model.openai.internal.chat.SystemMessage.from(TEXT),
                        dev.langchain4j.model.openai.internal.chat.UserMessage.builder()
                                .addText(TEXT)
                                .addImageUrl(IMAGE)
                                .build())
                .build();
    }
}
