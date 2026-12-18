package com.comet.opik.domain.template;

import java.util.Map;
import java.util.Set;

public interface TemplateParser {

    Set<String> extractVariables(String template);

    String render(String template, Map<String, ?> context);

    /** Renders a media URL template; a URL can be large inline data, so implementations may skip output limits. */
    default String renderMediaUrl(String template, Map<String, ?> context) {
        return render(template, context);
    }
}
