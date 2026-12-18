package com.comet.opik.domain.template;

import java.util.Map;
import java.util.Set;

public interface TemplateParser {

    Set<String> extractVariables(String template);

    /** Renders within what is left of the request's budget and charges the output to it. */
    String render(String template, Map<String, ?> context, RenderBudget budget);

    /** Renders a media URL template, charging the request's budget as the parser defines. */
    String renderMediaUrl(String template, Map<String, ?> context, RenderBudget budget);
}
