package com.comet.opik.domain.template;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses and renders Python-style format string templates ({var}).
 * Supports simple variable substitution where {variable_name} is replaced
 * with the corresponding value from the context map.
 */
@Slf4j
public class PythonTemplateParser implements TemplateParser {

    // Matches {word_chars} not preceded by { and not followed by }
    private static final Pattern VARIABLE_PATTERN = Pattern.compile("(?<!\\{)\\{(\\w+)}(?!})");

    @Override
    public Set<String> extractVariables(String template) {
        Set<String> variables = new HashSet<>();

        if (StringUtils.isBlank(template)) {
            return variables;
        }

        Matcher matcher = VARIABLE_PATTERN.matcher(template);
        while (matcher.find()) {
            variables.add(matcher.group(1));
        }

        return variables;
    }

    @Override
    public String render(String template, Map<String, ?> context, @NonNull RenderBudget budget) {
        if (template == null) {
            return "";
        }

        Map<String, ?> safeContext = context != null ? context : Map.of();
        Matcher matcher = VARIABLE_PATTERN.matcher(template);
        StringBuilder result = new StringBuilder();
        int templateOffset = 0;

        while (matcher.find()) {
            String varName = matcher.group(1);
            Object value = safeContext.get(varName);
            String replacement = value != null ? value.toString() : matcher.group(0);
            budget.charge((long) (matcher.start() - templateOffset) + replacement.length());
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
            templateOffset = matcher.end();
        }
        budget.charge(template.length() - templateOffset);
        matcher.appendTail(result);

        return result.toString();
    }

    /** Python templates have no single-variable form, so a media URL renders and counts as text. */
    @Override
    public String renderMediaUrl(String template, Map<String, ?> context, @NonNull RenderBudget budget) {
        return render(template, context, budget);
    }
}
