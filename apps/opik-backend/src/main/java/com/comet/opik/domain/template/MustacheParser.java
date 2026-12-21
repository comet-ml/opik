package com.comet.opik.domain.template;

import com.comet.opik.domain.llm.ProviderFailures;
import com.github.mustachejava.Code;
import com.github.mustachejava.DefaultMustacheFactory;
import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheException;
import com.github.mustachejava.MustacheFactory;
import com.github.mustachejava.codes.DynamicPartialCode;
import com.github.mustachejava.codes.PartialCode;
import com.github.mustachejava.codes.ValueCode;
import com.github.mustachejava.reflect.Guard;
import com.github.mustachejava.reflect.ReflectionObjectHandler;
import com.github.mustachejava.util.Wrapper;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Singleton
public class MustacheParser implements TemplateParser {

    private static final MustacheFactory MF = createFactory();

    private static final String SINGLE_VARIABLE_PROBE = "single-variable-probe";

    /**
     * Renders values as written: every consumer feeds an LLM, and escaping a substituted trace input hid its
     * JSON structure from the judge (OPIK-7354). Escaping also mangled {@code =} and backticks, not just
     * quotes. Matches the frontend preview and {@link PythonTemplateParser}, which never escaped.
     * <p>
     * Templates are user-authored and must be self-contained: the resolver returns no reader, so partials
     * ({@code {{> name}}}) and inheritance ({@code {{< name}}}) fail to compile instead of loading a resource from
     * the classpath, the filesystem or a URI. Section nesting is bounded by {@link NestingLimitedParser}.
     */
    private static MustacheFactory createFactory() {
        var factory = new DefaultMustacheFactory(resourceName -> null) {
            @Override
            public void encode(String value, Writer writer) {
                try {
                    writer.write(value);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }

            @Override
            protected NestingLimitedParser createParser() {
                return new NestingLimitedParser(this);
            }
        };
        factory.setObjectHandler(new MapKeysObjectHandler());
        return factory;
    }

    /**
     * Resolves names only as keys of {@link Map} scopes, including dotted paths through nested maps and keys that
     * contain dots. Any other scope, such as a string pushed by a section, resolves nothing, so lookup falls through
     * to the enclosing scopes as for a missing key.
     */
    private static final class MapKeysObjectHandler extends ReflectionObjectHandler {

        /**
         * Delegates to the reflective lookup only for {@link Map} scopes, which reads keys. Returns {@code null} for
         * any other scope, so the name is looked up in the enclosing scopes.
         */
        @Override
        protected Wrapper findWrapper(
                int scopeIndex, Wrapper[] wrappers, List<Guard> guards, Object scope, String name) {
            if (coerce(scope) instanceof Map) {
                return super.findWrapper(scopeIndex, wrappers, guards, scope, name);
            }
            return null;
        }
    }

    @Override
    public Set<String> extractVariables(String template) {
        Set<String> variables = new HashSet<>();

        if (StringUtils.isBlank(template)) {
            return variables;
        }

        try {
            Mustache mustache = MF.compile(new StringReader(template), "template");
            collectVariables(mustache.getCodes(), variables);
            return variables;
        } catch (MustacheException | IllegalArgumentException ex) {
            log.warn("Failed to parse Mustache template for variable extraction, error type '{}'",
                    ProviderFailures.rootType(ex), ProviderFailures.redacted(ex));
            return Set.of();
        }
    }

    @Override
    public String render(String template, Map<String, ?> context, @NonNull RenderBudget budget) {
        if (template == null) {
            return "";
        }
        return execute(compile(template), context, budget);
    }

    /**
     * A URL that is a single variable takes its stored value as is and counts as media: inline media data can be far
     * larger than the render budget while costing few tokens. Any other URL template renders and counts as text.
     */
    @Override
    public String renderMediaUrl(String template, Map<String, ?> context, @NonNull RenderBudget budget) {
        if (template == null) {
            return "";
        }
        var compiled = compile(template);
        return singleVariableName(compiled)
                .map(context::get)
                .filter(String.class::isInstance)
                .map(value -> budget.media((String) value))
                .orElseGet(() -> execute(compiled, context, budget));
    }

    /** The variable a template consists of alone, in any of its forms and under any delimiters. */
    public Optional<String> singleVariableName(@NonNull String template) {
        try {
            return singleVariableName(MF.compile(new StringReader(template), "template"));
        } catch (MustacheException ex) {
            return Optional.empty();
        }
    }

    /**
     * The template writes exactly one variable's value and nothing else, in any context. It has one top-level
     * variable, no other top-level code that could write or load in a real render (a section or block with content,
     * or an include), and executing it with only that variable set writes exactly its value, which rules out
     * surrounding text. Derived from the compiled template, so it follows mustache.java's grammar rather than a
     * second one. Anything it can't establish is not a single variable, so it renders and counts as text.
     */
    private Optional<String> singleVariableName(Mustache compiled) {
        var codes = compiled.getCodes();
        var values = Arrays.stream(codes)
                .filter(ValueCode.class::isInstance)
                .map(ValueCode.class::cast)
                .toList();
        if (values.size() != 1 || Arrays.stream(codes).anyMatch(MustacheParser::canWriteOrLoad)) {
            return Optional.empty();
        }
        var name = values.getFirst().getName();
        try {
            var output = compiled.execute(new StringWriter(), Map.of(name, SINGLE_VARIABLE_PROBE)).toString();
            return SINGLE_VARIABLE_PROBE.equals(output) ? Optional.of(name) : Optional.empty();
        } catch (MustacheException ex) {
            return Optional.empty();
        }
    }

    /**
     * Whether a top-level code other than the variable could add output or load a template when rendered with the
     * real context, which the probe can't see: a section or block with content, or an include.
     */
    private static boolean canWriteOrLoad(Code code) {
        if (code instanceof ValueCode) {
            return false;
        }
        var nested = code.getCodes();
        return (nested != null && nested.length > 0) || code instanceof PartialCode
                || code instanceof DynamicPartialCode;
    }

    private Mustache compile(String template) {
        try {
            return MF.compile(new StringReader(template), "template");
        } catch (MustacheException ex) {
            throw invalidTemplate(ex);
        }
    }

    private String execute(Mustache compiled, Map<String, ?> context, RenderBudget budget) {
        try (Writer writer = compiled.execute(new BoundedWriter(budget), context)) {
            writer.flush();
            return writer.toString();
        } catch (MustacheException ex) {
            if (budget.isExceeded()) {
                throw budget.exceededException();
            }
            throw invalidTemplate(ex);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render template", e);
        }
    }

    /** Mustache messages quote the template, which is user content: keep the exception types, not the text. */
    private static IllegalArgumentException invalidTemplate(MustacheException ex) {
        return new IllegalArgumentException("Invalid Mustache template", ProviderFailures.redacted(ex));
    }

    private static void collectVariables(Code[] codes, Set<String> variables) {
        for (Code code : codes) {
            if (Objects.requireNonNull(code) instanceof ValueCode valueCode) {
                variables.add(valueCode.getName());
            } else {
                Optional.ofNullable(code)
                        .map(Code::getCodes)
                        .map(it -> it.length > 0)
                        .ifPresent(it -> collectVariables(code.getCodes(), variables));
            }
        }
    }

}
