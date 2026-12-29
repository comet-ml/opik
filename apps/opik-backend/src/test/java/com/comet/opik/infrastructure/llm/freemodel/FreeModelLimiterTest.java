package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.infrastructure.auth.FreeModelWorkspaces;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
import com.comet.opik.infrastructure.ratelimit.RateLimitService;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What a judge's request counts. {@code ChatCompletionsResourceTest} covers the limits through the endpoint. */
@ExtendWith(MockitoExtension.class)
class FreeModelLimiterTest {

    private static final String TEXT = RandomStringUtils.secure().nextAlphanumeric(100);
    /** Four messages of 100 characters, 4 characters per token, rounded up. */
    private static final long REQUEST_TOKENS = 101;

    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final String organizationId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final FreeModelConfig config = new FreeModelConfig();

    @Mock
    private FreeModelWorkspaces workspaces;
    @Mock
    private RateLimitService rateLimitService;

    private FreeModelLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new FreeModelLimiter(config, workspaces, rateLimitService);
    }

    @ParameterizedTest
    @CsvSource({"101, false", "100, true"})
    void acquireChecksTheSizeOfOneCall(long maxTokensPerCall, boolean refused) {
        config.setMaxTokensPerCall(maxTokensPerCall);

        assertAcquire(refused ? Reason.FREE_MODEL_REQUEST_TOO_LARGE : null);
        verifyNoInteractions(workspaces, rateLimitService);
    }

    @ParameterizedTest
    @CsvSource({"true, 500, false", "true, 500, true", "false, 1000, false", "false, 1000, true"})
    void acquireCountsAgainstTheOrganizationsPlan(boolean freePlan, long expectedLimit, boolean exceeded) {
        config.setDailyTokensFreePlan(500);
        config.setDailyTokensPaidPlan(1_000);
        when(workspaces.isFreePlan(workspaceId)).thenReturn(freePlan);
        when(workspaces.organizationId(workspaceId)).thenReturn(Mono.just(organizationId));
        limiterAnswers(expectedLimit, organizationId, exceeded);

        assertAcquire(exceeded ? Reason.FREE_MODEL_DAILY_LIMIT : null);
    }

    @Test
    void acquireCountsAWorkspaceWithoutAKnownOrganizationOnItsOwn() {
        config.setDailyTokensPaidPlan(1_000);
        when(workspaces.organizationId(workspaceId)).thenReturn(Mono.empty());
        limiterAnswers(1_000, workspaceId, true);

        assertAcquire(Reason.FREE_MODEL_DAILY_LIMIT);
    }

    /** The rate limiter would let such a call through. */
    @Test
    void acquireRefusesACallOverTheWholeDailyLimitWithoutAskingTheRateLimiter() {
        config.setDailyTokensPaidPlan(REQUEST_TOKENS - 1);
        when(workspaces.organizationId(workspaceId)).thenReturn(Mono.just(organizationId));

        assertAcquire(Reason.FREE_MODEL_DAILY_LIMIT);
        verifyNoInteractions(rateLimitService);
    }

    @ParameterizedTest
    @CsvSource({"true, 0, 1", "false, 1, 0"})
    void acquireDoesNotLimitAPlanWithoutALimit(boolean freePlan, long freePlanTokens, long paidPlanTokens) {
        config.setDailyTokensFreePlan(freePlanTokens);
        config.setDailyTokensPaidPlan(paidPlanTokens);
        when(workspaces.isFreePlan(workspaceId)).thenReturn(freePlan);
        when(workspaces.organizationId(workspaceId)).thenReturn(Mono.just(organizationId));

        assertAcquire(null);
        verifyNoInteractions(rateLimitService);
    }

    @ParameterizedTest
    @CsvSource({"101, false", "100, true"})
    void acquireChecksOnlyTheSizeForAnUnlimitedOrganization(long maxTokensPerCall, boolean refused) {
        config.setMaxTokensPerCall(maxTokensPerCall);
        config.setDailyTokensPaidPlan(1);
        config.setUnlimitedOrganizations(Set.of(organizationId));
        if (!refused) {
            when(workspaces.organizationId(workspaceId)).thenReturn(Mono.just(organizationId));
        }

        assertAcquire(refused ? Reason.FREE_MODEL_REQUEST_TOO_LARGE : null);
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void acquireIgnoresOtherModels() {
        config.setMaxTokensPerCall(1);
        config.setDailyTokensPaidPlan(1);

        assertThatCode(() -> limiter.acquire(RandomStringUtils.secure().nextAlphanumeric(10), request(), workspaceId))
                .doesNotThrowAnyException();
        verifyNoInteractions(workspaces, rateLimitService);
    }

    private void limiterAnswers(long expectedLimit, String owner, boolean exceeded) {
        var bucket = "free_model_daily_tokens:%s:%s".formatted(expectedLimit, owner);
        when(rateLimitService.isLimitExceeded(REQUEST_TOKENS, bucket,
                new LimitConfig(bucket, bucket, expectedLimit, 86_400, null))).thenReturn(Mono.just(exceeded));
    }

    private void assertAcquire(Reason refusal) {
        if (refusal == null) {
            assertThatCode(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, request(), workspaceId))
                    .doesNotThrowAnyException();
        } else {
            assertThatThrownBy(() -> limiter.acquire(FreeModelConfig.FREE_MODEL, request(), workspaceId))
                    .isExactlyInstanceOf(ProviderRequestRefusedException.class)
                    .hasMessage(refusal.getMessage());
        }
    }

    private ChatRequest request() {
        var toolCall = ToolExecutionRequest.builder().id("1").name("tool").arguments("{}").build();
        return ChatRequest.builder()
                .messages(SystemMessage.from(TEXT),
                        UserMessage.from(TextContent.from(TEXT),
                                ImageContent.from("https://example.com/" + TEXT.repeat(50))),
                        AiMessage.from(TEXT, List.of(toolCall)),
                        ToolExecutionResultMessage.from(toolCall, TEXT))
                .build();
    }
}
