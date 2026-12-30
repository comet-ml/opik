package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What {@code ChatCompletionsResourceTest} doesn't reach through the endpoints. */
@ExtendWith(MockitoExtension.class)
class FreeModelLimiterTest {

    /** Four messages of 100 characters: 100 tokens. */
    private static final String TEXT = RandomStringUtils.secure().nextAlphanumeric(100);

    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final String organizationId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final FreeModelConfig config = new FreeModelConfig();

    @Mock
    private FreeModelStore store;

    private FreeModelLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new FreeModelLimiter(config, store);
    }

    @Test
    void checkRefusesARequestOverTheSizeLimit() {
        config.setMaxTokensPerCall(101);
        check(FreeModelConfig.FREE_MODEL);

        verifyNoInteractions(store);

        when(store.organizationId(workspaceId, null)).thenReturn(Mono.just(organizationId));
        config.setMaxTokensPerCall(100);
        assertRefused(() -> check(FreeModelConfig.FREE_MODEL), Reason.FREE_MODEL_REQUEST_TOO_LARGE);

        config.setUnlimitedOrganizations(Set.of(organizationId));
        check(FreeModelConfig.FREE_MODEL);
    }

    @ParameterizedTest
    @CsvSource({"true, 0, 1", "false, 1, 0"})
    void checkDailyLimitSkipsAPlanWithoutALimit(boolean freePlan, long freePlanTokens, long paidPlanTokens) {
        config.setDailyTokensFreePlan(freePlanTokens);
        config.setDailyTokensPaidPlan(paidPlanTokens);
        when(store.isFreePlan(workspaceId)).thenReturn(freePlan);
        when(store.organizationId(workspaceId, null)).thenReturn(Mono.just(organizationId));

        limiter.checkDailyLimit(workspaceId, null, UUID.randomUUID(), () -> {
        });

        verify(store, never()).tokensOf(organizationId);
    }

    @Test
    void checkDailyLimitSavesTheOrganizationForTheSizeLimit() {
        config.setMaxTokensPerCall(1);
        when(store.organizationId(workspaceId, organizationId)).thenReturn(Mono.just(organizationId));

        limiter.checkDailyLimit(workspaceId, organizationId, UUID.randomUUID(), () -> {
        });

        verify(store).organizationId(workspaceId, organizationId);
    }

    @Test
    void countAddsToTheOrganizationOrToAWorkspaceWithoutAKnownOne() {
        config.setDailyTokensPaidPlan(1);
        when(store.organizationId(workspaceId, null)).thenReturn(Mono.just(organizationId), Mono.empty());

        limiter.count(FreeModelConfig.FREE_MODEL, workspaceId, 42);
        limiter.count(FreeModelConfig.FREE_MODEL, workspaceId, 7);
        limiter.count(FreeModelConfig.FREE_MODEL, workspaceId, null);

        verify(store).addTokens(organizationId, 42);
        verify(store).addTokens(workspaceId, 7);
    }

    @Test
    void otherModelsAreNotLimited() {
        config.setMaxTokensPerCall(1);
        config.setDailyTokensPaidPlan(1);

        var model = RandomStringUtils.secure().nextAlphanumeric(10);

        limiter.checkSize(model, request(), workspaceId);
        limiter.count(model, workspaceId, 1);

        verifyNoInteractions(store);
    }

    private void check(String model) {
        limiter.checkSize(model, request(), workspaceId);
    }

    private void assertRefused(Runnable check, Reason reason) {
        assertThatThrownBy(check::run)
                .isExactlyInstanceOf(ProviderRequestRefusedException.class)
                .hasMessage(reason.getMessage());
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
