package com.comet.opik.domain.template;

import com.comet.opik.infrastructure.TemplateConfig;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * The most characters one request may render from templates. Set once at startup, like the encryption key, because
 * parsers are also created outside dependency injection; rendering fails until it is set.
 */
@UtilityClass
public class RenderLimit {

    private static volatile int maxRenderedChars;

    public static void setConfig(@NonNull TemplateConfig config) {
        maxRenderedChars = config.getMaxRenderedChars();
    }

    public static int max() {
        int limit = maxRenderedChars;
        if (limit < 1) {
            throw new IllegalStateException("Template limits are not configured");
        }
        return limit;
    }

    public static void require(long chars) {
        int limit = max();
        if (chars > limit) {
            throw new ExceededException(limit);
        }
    }

    static final class ExceededException extends IllegalArgumentException {

        ExceededException(int maxChars) {
            super("Rendered template exceeds '%d' characters".formatted(maxChars));
        }
    }
}
