package com.comet.opik.domain.token_usage;

import com.comet.opik.domain.token_usage.format.BilledKeys;
import com.comet.opik.domain.token_usage.format.UsageFormats;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * The usage keys the formats bill as tokens. A priced field on one would bill those tokens twice. Keys match after the
 * formats' own normalization, so camelCase and namespaced spellings count too.
 */
@UtilityClass
public class BilledUsageKeys {

    public static boolean isBilled(@NonNull String key) {
        return BilledKeys.isBilled(key);
    }

    /** camelCase and dashes to snake case, lower case, and the namespaces some clients prefix every key with dropped. */
    public static String normalize(@NonNull String key) {
        return BilledKeys.normalize(key);
    }

    /** Whether the provider's usage reports a built-in slice's tokens, like audio or reasoning, on their own. */
    public static boolean reportsSlice(@NonNull String provider, @NonNull String fieldKey) {
        return UsageFormats.reportsSlice(provider, fieldKey);
    }
}
