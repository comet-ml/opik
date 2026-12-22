package com.comet.opik.domain.token_usage;

import com.comet.opik.domain.token_usage.format.UsageFormats;
import com.comet.opik.domain.token_usage.model.OpenAiLikeUsage;
import com.comet.opik.domain.token_usage.model.OriginalUsage;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import com.comet.opik.domain.token_usage.model.UsageWarning;
import jakarta.annotation.Nullable;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.comet.opik.domain.token_usage.model.OpenAiLikeUsage.COMPLETION_TOKENS;
import static com.comet.opik.domain.token_usage.model.OpenAiLikeUsage.PROMPT_TOKENS;
import static com.comet.opik.domain.token_usage.model.OpenAiLikeUsage.TOTAL_TOKENS;

/**
 * Builds a {@link SpanUsage} from a span's usage map. The provider picks its official format, and the first of that
 * format's input variants that matches the usage fills the native record. A span with no provider is read like one from
 * a provider without a format of its own. The provider is never inferred from the usage.
 * Pure and stateless: it doesn't log or emit metrics, it returns warnings for the caller to count.
 */
@UtilityClass
public class SpanUsageFactory {

    /**
     * @param provider a LiteLLM provider name, as {@code ProviderRegistry} resolves it, or {@code null} when the span
     *                 has none.
     */
    public SpanUsage create(@Nullable String provider, @Nullable Map<String, Integer> usage) {
        var original = OriginalUsage.from(usage);
        if (original.keys().isEmpty()) {
            return withoutNativeUsage(original, List.of());
        }
        // Read only from its totals, a span with no provider would bill its cached tokens at the input rate, whatever
        // cache rates the organization's any-provider row sets.
        var warnings = new ArrayList<UsageWarning>();
        var nativeUsage = UsageFormats.normalize(provider, original, warnings);
        if (nativeUsage.isEmpty()) {
            // The warning counts usage that a provider's own format can't read. A span that names no provider has none.
            return withoutNativeUsage(original, StringUtils.isBlank(provider)
                    ? List.of()
                    : List.of(UsageWarning.noMatchingVariant(provider, original.keys().keySet())));
        }
        return new SpanUsage(original, nativeUsage.get(), nativeUsage.get().toOpenAiLike(), List.copyOf(warnings));
    }

    /**
     * Without a native record, the totals are the client's own. Every format reads usage that has {@code prompt_tokens},
     * so a prompt and a completion to add up into a missing total never get here.
     */
    private SpanUsage withoutNativeUsage(OriginalUsage original, List<UsageWarning> warnings) {
        var clientKeys = original.nested() ? original.outerKeys() : original.keys();
        return new SpanUsage(original, null, new OpenAiLikeUsage(asLong(clientKeys.get(PROMPT_TOKENS)),
                asLong(clientKeys.get(COMPLETION_TOKENS)), asLong(clientKeys.get(TOTAL_TOKENS)), null), warnings);
    }

    private Long asLong(Integer value) {
        return value == null ? null : value.longValue();
    }
}
