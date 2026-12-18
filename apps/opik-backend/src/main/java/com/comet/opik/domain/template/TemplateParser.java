package com.comet.opik.domain.template;

import java.util.Map;
import java.util.Set;

public interface TemplateParser {

    Set<String> extractVariables(String template);

    String render(String template, Map<String, ?> context);

    /** Renders a media URL template, counting the result against the request's budget as rendered text. */
    default String renderMediaUrl(String template, Map<String, ?> context, RenderBudget budget) {
        return budget.text(render(template, context));
    }
}
