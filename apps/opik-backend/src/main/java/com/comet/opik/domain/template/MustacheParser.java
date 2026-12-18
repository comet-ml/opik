package com.comet.opik.domain.template;

import com.comet.opik.infrastructure.TemplateConfig;
import com.github.mustachejava.Code;
import com.github.mustachejava.DefaultMustacheFactory;
import com.github.mustachejava.Mustache;
import com.github.mustachejava.MustacheException;
import com.github.mustachejava.MustacheFactory;
import com.github.mustachejava.codes.ValueCode;
import com.github.mustachejava.reflect.Guard;
import com.github.mustachejava.reflect.ReflectionObjectHandler;
import com.github.mustachejava.util.Wrapper;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.io.Writer;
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

    private static volatile int maxRenderedChars;

    public static void setConfig(@NonNull TemplateConfig config) {
        maxRenderedChars = config.getMaxRenderedChars();
    }

    /**
     * Renders values as written: every consumer feeds an LLM, and escaping a substituted trace input hid its
     * JSON structure from the judge (OPIK-7354). Escaping also mangled {@code =} and backticks, not just
     * quotes. Matches the frontend preview and {@link PythonTemplateParser}, which never escaped.
     * <p>
     * Templates are user-authored and must be self-contained: the resolver returns no reader, so partials
     * ({@code {{> name}}}) and inheritance ({@code {{< name}}}) fail to compile instead of loading a resource from
     * the classpath, the filesystem or a URI.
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
            // Initialize Mustache Factory
            Mustache mustache = MF.compile(new StringReader(template), "template");

            // Get the root node of the template
            Code[] codes = mustache.getCodes();
            collectVariables(codes, variables);

            return variables;
        } catch (MustacheException | IllegalArgumentException ex) {
            log.warn("Failed to parse Mustache template for variable extraction", ex);
            return variables; // Return empty set when parsing fails
        } catch (StackOverflowError error) {
            log.warn("Mustache template nests too deeply for variable extraction");
            return Set.of();
        }
    }

    @Override
    public String render(String template, Map<String, ?> context) {
        if (template == null) {
            return "";
        }

        if (maxRenderedChars < 1) {
            throw new IllegalStateException("Template limits are not configured");
        }

        try {
            Mustache mustache = MF.compile(new StringReader(template), "template");
            return renderTemplate(context, mustache);
        } catch (MustacheException ex) {
            var limitExceeded = ExceptionUtils.throwableOfType(ex, RenderLimitExceededException.class);
            if (limitExceeded != null) {
                log.warn("Rendered Mustache template exceeds the limit");
                throw limitExceeded;
            }
            log.error("Failed to parse Mustache template for rendering:", ex);
            throw new IllegalArgumentException("Invalid Mustache template", ex);
        } catch (StackOverflowError error) {
            log.warn("Mustache template nests too deeply for rendering");
            throw new IllegalArgumentException("Invalid Mustache template: nested too deeply");
        }
    }

    private String renderTemplate(Map<String, ?> context, Mustache mustache) {
        try (Writer writer = mustache.execute(new BoundedWriter(maxRenderedChars), context)) {
            writer.flush();
            return writer.toString();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to render template", e);
        }
    }

    private static final class RenderLimitExceededException extends IllegalArgumentException {

        private RenderLimitExceededException(int maxChars) {
            super("Rendered template exceeds '%d' characters".formatted(maxChars));
        }
    }

    /** Fails as soon as the output would exceed the limit, so one render can't exhaust the heap. */
    private static final class BoundedWriter extends Writer {

        private final StringBuilder output = new StringBuilder();
        private final int maxChars;

        private BoundedWriter(int maxChars) {
            this.maxChars = maxChars;
        }

        @Override
        public void write(char[] chars, int offset, int length) {
            if (length > maxChars - output.length()) {
                throw new RenderLimitExceededException(maxChars);
            }
            output.append(chars, offset, length);
        }

        @Override
        public void write(String value, int offset, int length) {
            if (length > maxChars - output.length()) {
                throw new RenderLimitExceededException(maxChars);
            }
            output.append(value, offset, offset + length);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        @Override
        public String toString() {
            return output.toString();
        }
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
