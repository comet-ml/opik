package com.comet.opik.domain.token_usage.format;

import com.comet.opik.domain.token_usage.model.NativeUsage;
import com.comet.opik.domain.token_usage.model.OriginalUsage;
import com.comet.opik.domain.token_usage.model.UsageWarning;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The official usage formats, picked by provider. Providers are LiteLLM provider names, as {@code ProviderRegistry}
 * returns them. Providers without a format of their own get OpenAI's, since most serve OpenAI-compatible APIs.
 */
@UtilityClass
public class UsageFormats {

    private static final String REASONING_TOKENS = "reasoning_tokens";

    static final UsageFormat ANTHROPIC = new AnthropicUsageFormat();
    static final UsageFormat OPENAI = new OpenAiUsageFormat();
    static final UsageFormat GEMINI = new GeminiUsageFormat();
    static final UsageFormat BEDROCK_CONVERSE = new BedrockConverseUsageFormat();

    static final List<UsageFormat> ALL = List.of(ANTHROPIC, OPENAI, GEMINI, BEDROCK_CONVERSE);

    private static final Map<String, UsageFormat> FORMAT_BY_PROVIDER = Map.of(
            "anthropic", ANTHROPIC,
            "vertex_ai-anthropic_models", ANTHROPIC,
            "gemini", GEMINI,
            "vertex_ai-language-models", GEMINI,
            // LiteLLM's own provider for Vertex calls, where Gemini is the native model family.
            "vertex_ai", GEMINI,
            "bedrock", BEDROCK_CONVERSE,
            "bedrock_converse", BEDROCK_CONVERSE);

    /**
     * The provider's native usage, from the first input variant of its format that matches the usage, or empty when
     * none does. The SDK keeps whatever provider keys it received under {@code original_usage.*}, which can be only a
     * few details (cached or audio tokens) next to its own OpenAI-style totals; when its format can't read those, the
     * two are read together as OpenAI usage.
     */
    public Optional<NativeUsage> normalize(@NonNull String provider, @NonNull OriginalUsage original,
            @NonNull List<UsageWarning> warnings) {
        return forProvider(provider).normalize(provider, original, warnings)
                .or(() -> original.nested()
                        ? OPENAI.normalize(provider, original.withOuterKeys(), warnings)
                        : Optional.empty());
    }

    /**
     * Whether the provider's format reports {@code fieldKey}'s tokens on their own, so a rate on that built-in slice
     * can bill: OpenAI's reports audio and reasoning, Gemini's only reasoning, Anthropic's and Bedrock's neither.
     */
    public boolean reportsSlice(@NonNull String provider, @NonNull String fieldKey) {
        UsageFormat format = forProvider(provider);
        if (format == OPENAI) {
            return true;
        }
        return format == GEMINI && REASONING_TOKENS.equals(fieldKey);
    }

    UsageFormat forProvider(@NonNull String provider) {
        return FORMAT_BY_PROVIDER.getOrDefault(provider, OPENAI);
    }

    static Set<String> providersWithOwnFormat() {
        return FORMAT_BY_PROVIDER.keySet();
    }
}
