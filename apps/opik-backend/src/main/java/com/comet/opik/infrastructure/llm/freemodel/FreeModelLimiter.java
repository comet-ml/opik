package com.comet.opik.infrastructure.llm.freemodel;

import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.comet.opik.utils.JsonUtils;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Limits the size of a request to the free model, estimated from its length without the images of a judge's, and the
 * tokens an organization uses in a day, as the provider reports them for the calls that worked. Every organization
 * shares the free model's provider key. Calls that run at the same time can together go over the daily limit, as each
 * one counts when it ends.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class FreeModelLimiter {

    private static final int CHARS_PER_TOKEN = 4;
    private static final AttributeKey<String> REASON_KEY = AttributeKey.stringKey("reason");

    private final @NonNull @Config("freeModel") FreeModelConfig config;
    private final @NonNull FreeModelStore store;
    private final LongCounter tokensUsed = GlobalOpenTelemetry.getMeter("free_model")
            .counterBuilder("free_model_tokens_total")
            .setDescription("Tokens used on the free model, by workspace, while a daily limit is set")
            .build();
    private final LongCounter refusals = GlobalOpenTelemetry.getMeter("free_model")
            .counterBuilder("free_model_refusals_total")
            .setDescription("Requests to the free model refused by its limits, by workspace and reason")
            .build();

    /**
     * Remembers the workspace's organization when a limit needs it, as the calls run without the caller's
     * credentials. Reads the credentials from the reactive context.
     */
    public Mono<Void> remember(@NonNull String workspaceId) {
        return config.hasLimits() ? store.organizationId(workspaceId, null).then() : Mono.empty();
    }

    /** Throws {@link ProviderRequestRefusedException} when a chat completion is over a limit. */
    public void check(@NonNull ChatCompletionRequest request, @NonNull String workspaceId) {
        // The whole request, since its tools and response format reach the model too.
        checkSize(request.model(), workspaceId,
                () -> JsonUtils.getSerializedLength(JsonUtils.valueToTree(request)));
        if (FreeModelConfig.FREE_MODEL.equals(request.model()) && config.hasDailyLimit()) {
            checkDailyLimit(workspaceId, null);
        }
    }

    /**
     * Checks only the size of a judge's request. {@link #checkDailyLimit} runs before the judge does any work, and a
     * judge that started finishes, also when its own calls go over the daily limit.
     */
    public void checkSize(@NonNull String model, @NonNull ChatRequest request, @NonNull String workspaceId) {
        checkSize(model, workspaceId, () -> request.messages().stream().mapToLong(this::textLength).sum());
    }

    /**
     * Whether a chunk is the usage that the limits asked the provider for and the client didn't. It has no choices, which
     * the client may not expect.
     */
    public boolean isUnrequestedUsage(@NonNull ChatCompletionRequest request, @NonNull ChatCompletionResponse chunk) {
        return FreeModelConfig.FREE_MODEL.equals(request.model()) && config.hasLimits()
                && chunk.usage() != null && CollectionUtils.isEmpty(chunk.choices())
                && (request.streamOptions() == null || !Boolean.TRUE.equals(request.streamOptions().includeUsage()));
    }

    /** Counts the tokens of a call that worked, as the provider reported them. */
    public void count(@NonNull String model, @NonNull String workspaceId, Integer tokens) {
        if (!FreeModelConfig.FREE_MODEL.equals(model) || !config.hasDailyLimit()) {
            return;
        }
        if (tokens == null) {
            log.warn("The daily limit missed a free model call: the provider sent no usage, workspaceId '{}'",
                    workspaceId);
            return;
        }
        tokensUsed.add(tokens, Attributes.of(ErrorMetricsResolver.WORKSPACE_ID_KEY, workspaceId));
        store.addTokens(ownerOf(workspaceId, null), tokens);
    }

    /**
     * Checks only the daily limit, before a judge does any work.
     *
     * @param organizationId the workspace's organization, when the caller knows it
     * @param report         runs for the first refusal of the rule in a day
     */
    public void checkDailyLimit(@NonNull String workspaceId, String organizationId, @NonNull UUID ruleId,
            @NonNull Runnable report) {
        // Without a daily limit it still saves the organization, which checkSize needs and doesn't get.
        if (!config.hasLimits()) {
            return;
        }
        try {
            checkDailyLimit(workspaceId, organizationId);
        } catch (ProviderRequestRefusedException refused) {
            if (store.isFirstReport(ruleId)) {
                report.run();
            }
            throw refused;
        }
    }

    private void checkSize(String model, String workspaceId, LongSupplier length) {
        if (FreeModelConfig.FREE_MODEL.equals(model) && config.getMaxTokensPerCall() > 0
                && length.getAsLong() / CHARS_PER_TOKEN >= config.getMaxTokensPerCall()
                && !config.getUnlimitedOrganizations().contains(ownerOf(workspaceId, null))) {
            throw refused(Reason.FREE_MODEL_REQUEST_TOO_LARGE, workspaceId);
        }
    }

    private void checkDailyLimit(String workspaceId, String organizationId) {
        var owner = ownerOf(workspaceId, organizationId);
        if (config.getUnlimitedOrganizations().contains(owner)) {
            return;
        }
        // The plan only sets the limit: the tokens are counted once, whatever the plan of each workspace is.
        long dailyTokens = store.isFreePlan(workspaceId)
                ? config.getDailyTokensFreePlan()
                : config.getDailyTokensPaidPlan();
        if (dailyTokens > 0 && store.tokensOf(owner) >= dailyTokens) {
            throw refused(Reason.FREE_MODEL_DAILY_LIMIT, workspaceId);
        }
    }

    private String ownerOf(String workspaceId, String organizationId) {
        return store.organizationId(workspaceId, organizationId).defaultIfEmpty(workspaceId).block();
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

    private ProviderRequestRefusedException refused(Reason reason, String workspaceId) {
        refusals.add(1, Attributes.of(ErrorMetricsResolver.WORKSPACE_ID_KEY, workspaceId,
                REASON_KEY, reason.name().toLowerCase()));
        return new ProviderRequestRefusedException(reason);
    }
}
