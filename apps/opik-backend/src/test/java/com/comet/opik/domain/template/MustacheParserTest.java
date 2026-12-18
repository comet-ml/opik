package com.comet.opik.domain.template;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TemplateConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("MustacheParser Test")
class MustacheParserTest {

    private static final TemplateConfig TEMPLATE_CONFIG = TestConfigUtils.loadConfigTest().getTemplates();
    private static final int MAX_RENDERED_CHARS = TEMPLATE_CONFIG.getMaxRenderedChars();

    private MustacheParser mustacheParser;

    @BeforeEach
    void setUp() {
        RenderLimit.setConfig(TEMPLATE_CONFIG);
        mustacheParser = new MustacheParser();
    }

    @Test
    @DisplayName("should extract variables from valid template")
    void shouldExtractVariablesFromValidTemplate() {
        String template = "Hello {{name}}, you are {{age}} years old and live in {{city}}.";

        Set<String> variables = mustacheParser.extractVariables(template);

        assertThat(variables).containsExactlyInAnyOrder("name", "age", "city");
    }

    @Test
    @DisplayName("should return empty set for template without variables")
    void shouldReturnEmptySetForTemplateWithoutVariables() {
        String template = "Hello world, this is a simple text without variables.";

        Set<String> variables = mustacheParser.extractVariables(template);

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should handle malformed template with unclosed tag")
    void shouldHandleMalformedTemplateWithUnclosedTag() {
        String malformedTemplate = "Hello {{name}}, this is a malformed template with {{unclosed";

        Set<String> variables = mustacheParser.extractVariables(malformedTemplate);

        // Should return empty set instead of throwing exception
        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should handle malformed template with unclosed mustache tag")
    void shouldHandleMalformedTemplateWithUnclosedMustacheTag() {
        String malformedTemplate = "Hello {{name}}, this is a malformed template with {{#section}} but no closing";

        Set<String> variables = mustacheParser.extractVariables(malformedTemplate);

        // Should return empty set instead of throwing exception
        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should render valid template with context")
    void shouldRenderValidTemplateWithContext() {
        String template = "Hello {{name}}, you are {{age}} years old.";
        Map<String, Object> context = Map.of("name", "John", "age", 30);

        String result = mustacheParser.render(template, context);

        assertThat(result).isEqualTo("Hello John, you are 30 years old.");
    }

    @Test
    @DisplayName("should throw exception when rendering malformed template")
    void shouldThrowExceptionWhenRenderingMalformedTemplate() {
        String malformedTemplate = "Hello {{name}}, this is a malformed template with {{unclosed";
        Map<String, Object> context = Map.of("name", "John");

        assertThatThrownBy(() -> mustacheParser.render(malformedTemplate, context))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid Mustache template");
    }

    @Test
    @DisplayName("should handle null template")
    void shouldHandleNullTemplate() {
        Set<String> variables = mustacheParser.extractVariables(null);

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should handle empty template")
    void shouldHandleEmptyTemplate() {
        Set<String> variables = mustacheParser.extractVariables("");

        assertThat(variables).isEmpty();
    }

    @Nested
    @DisplayName("templates are self-contained")
    class SelfContainedTemplates {

        @ParameterizedTest
        @ValueSource(strings = {
                "Hello {{> banner.txt}} {{name}}",
                "Hello {{< banner.txt}}{{/banner.txt}} {{name}}",
                "{{=<% %>=}}Hello <%> banner.txt%> <%name%>"})
        @DisplayName("should reject templates that include other templates")
        void shouldRejectTemplatesThatIncludeOtherTemplates(String template) {
            Map<String, Object> context = Map.of("name", "John");

            assertThatThrownBy(() -> mustacheParser.render(template, context))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid Mustache template");
            assertThat(mustacheParser.extractVariables(template)).isEmpty();
        }
    }

    @Nested
    @DisplayName("templates only read map keys")
    class MapKeysOnly {

        static Stream<Arguments> valueMembers() {
            return Stream.of(
                    Arguments.of("{{name.bytes}}", Map.of("name", "John")),
                    Arguments.of("{{name.length}}", Map.of("name", "John")),
                    Arguments.of("{{name.empty}}", Map.of("name", "John")),
                    Arguments.of("{{#name}}{{length}}{{/name}}", Map.of("name", "John")),
                    Arguments.of("{{items.size}}", Map.of("items", List.of("a", "b"))),
                    Arguments.of("{{age.class}}", Map.of("age", 30)),
                    Arguments.of("{{size}}", Map.of("name", "John")));
        }

        @ParameterizedTest
        @MethodSource("valueMembers")
        @DisplayName("should render empty for names that are not map keys")
        void shouldRenderEmptyForNamesThatAreNotMapKeys(String template, Map<String, Object> context) {
            String result = mustacheParser.render(template, context);

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("should read nested maps and keys containing dots")
        void shouldReadNestedMapsAndKeysContainingDots() {
            String template = "{{user.name}}|{{input.question}}|{{user.missing}}";
            Map<String, Object> context = Map.of(
                    "user", Map.of("name", "John"),
                    "input.question", "Who?");

            String result = mustacheParser.render(template, context);

            assertThat(result).isEqualTo("John|Who?|");
        }

        @Test
        @DisplayName("should render sections over lists, strings and missing values")
        void shouldRenderSectionsOverListsStringsAndMissingValues() {
            String template = """
                    {{#users}}{{name}};{{/users}}{{#tags}}{{.}},{{/tags}}\
                    {{^empty}}none{{/empty}}{{^missing}}missing{{/missing}}{{^blank}}blank{{/blank}}\
                    {{#flag}}on {{name}}{{/flag}}""";
            Map<String, Object> context = Map.of(
                    "users", List.of(Map.of("name", "a"), Map.of("name", "b")),
                    "tags", List.of("x", "y"),
                    "empty", List.of(),
                    "blank", "",
                    "flag", "yes",
                    "name", "John");

            String result = mustacheParser.render(template, context);

            assertThat(result).isEqualTo("a;b;x,y,nonemissingblankon John");
        }
    }

    @Nested
    @DisplayName("render limits")
    class RenderLimits {

        @Test
        @DisplayName("should reject a template whose name selects the included template at render time")
        void shouldRejectDynamicInclude() {
            Map<String, Object> context = Map.of("name", "banner.txt");

            assertThatThrownBy(() -> mustacheParser.render("Hello {{>*name}}", context))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid Mustache template");
        }

        @Test
        @DisplayName("should render output up to the limit")
        void shouldRenderOutputUpToLimit() {
            var value = "A".repeat(MAX_RENDERED_CHARS / 2);

            var actual = mustacheParser.render("{{x}}{{x}}", Map.of("x", value));

            assertThat(actual).isEqualTo(value.repeat(2));
        }

        @Test
        @DisplayName("should reject output over the limit")
        void shouldRejectOutputOverLimit() {
            var value = "A".repeat(MAX_RENDERED_CHARS / 2);

            assertThatThrownBy(() -> mustacheParser.render("{{x}}{{x}}!", Map.of("x", value)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Rendered template exceeds max characters '%d'".formatted(MAX_RENDERED_CHARS));
        }

        @Test
        @DisplayName("should keep a media URL that is a single variable as stored, whatever its size")
        void shouldKeepSingleVariableMediaUrlAsStored() {
            var value = "data:image/png;base64,%s".formatted("A".repeat(MAX_RENDERED_CHARS));

            var actual = mustacheParser.renderMediaUrl("{{ image }}", Map.of("image", value), new RenderBudget());

            assertThat(actual).isEqualTo(value);
        }

        @Test
        @DisplayName("should limit a media URL template that is not a single variable")
        void shouldLimitMediaUrlTemplateThatIsNotSingleVariable() {
            var value = "A".repeat(MAX_RENDERED_CHARS / 2);

            assertThatThrownBy(() -> mustacheParser.renderMediaUrl("{{image}}{{image}}!", Map.of("image", value),
                    new RenderBudget()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Rendered template exceeds max characters '%d'".formatted(MAX_RENDERED_CHARS));
        }

        @Test
        @DisplayName("should count a media URL built from a template as text against the request budget")
        void shouldCountTemplatedMediaUrlAsText() {
            var budget = new RenderBudget();
            var value = "A".repeat(MAX_RENDERED_CHARS / 2);
            mustacheParser.renderMediaUrl("{{image}}!", Map.of("image", value), budget);

            assertThatThrownBy(() -> mustacheParser.renderMediaUrl("{{image}}?", Map.of("image", value), budget))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Rendered template exceeds max characters '%d'".formatted(MAX_RENDERED_CHARS));
        }

        @Test
        @DisplayName("should count a media value from its second use against the request budget")
        void shouldCountRepeatedMediaValue() {
            var budget = new RenderBudget();
            var value = "A".repeat(MAX_RENDERED_CHARS / 2 + 1);
            var context = Map.of("image", value);
            mustacheParser.renderMediaUrl("{{image}}", context, budget);
            mustacheParser.renderMediaUrl("{{image}}", context, budget);

            assertThatThrownBy(() -> mustacheParser.renderMediaUrl("{{image}}", context, budget))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Rendered template exceeds max characters '%d'".formatted(MAX_RENDERED_CHARS));
        }

        static Stream<Arguments> singleVariableTemplates() {
            return Stream.of(
                    Arguments.of("{{image}}", Optional.of("image")),
                    Arguments.of("  {{ image }}  ", Optional.of("image")),
                    Arguments.of("{{{image}}}", Optional.of("image")),
                    Arguments.of("{{{ image }}}", Optional.of("image")),
                    Arguments.of("{{& image}}", Optional.of("image")),
                    Arguments.of("{{input.image}}", Optional.of("input.image")),
                    Arguments.of("{{#image}}x{{/image}}", Optional.empty()),
                    Arguments.of("{{^image}}", Optional.empty()),
                    Arguments.of("{{> image}}", Optional.empty()),
                    Arguments.of("{{! note}}", Optional.empty()),
                    Arguments.of("{{&}}", Optional.empty()),
                    Arguments.of("{{ }}", Optional.empty()),
                    Arguments.of("https://cdn/{{image}}", Optional.empty()),
                    Arguments.of("{{a}}{{b}}", Optional.empty()));
        }

        @ParameterizedTest
        @MethodSource("singleVariableTemplates")
        @DisplayName("should recognise templates made of one variable")
        void shouldRecogniseSingleVariableTemplates(String template, Optional<String> expected) {
            assertThat(MustacheParser.singleVariableName(template)).isEqualTo(expected);
        }

        @Test
        @Timeout(5)
        @DisplayName("should recognise single variables in time linear in the template length")
        void shouldRecogniseSingleVariablesInLinearTime() {
            var padded = "{{{x%s}}".formatted(" ".repeat(1_000_000));

            assertThat(MustacheParser.singleVariableName(padded)).isEmpty();
        }

        @Test
        @DisplayName("should reject templates nested too deeply")
        void shouldRejectTemplatesNestedTooDeeply() {
            var template = "%s%s".formatted("{{#a}}".repeat(20_000), "{{/a}}".repeat(20_000));

            assertThatThrownBy(() -> mustacheParser.render(template, Map.of("a", "1")))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid Mustache template");
            assertThat(mustacheParser.extractVariables(template)).isEmpty();
        }
    }

    @Nested
    @DisplayName("no HTML-escaping of substituted values (OPIK-7354)")
    class NoHtmlEscaping {

        @Test
        @DisplayName("should not HTML-escape special characters")
        void shouldNotHtmlEscapeSpecialCharacters() {
            String template = "Content: {{value}}";
            // Every character the escaping factory used to mangle, not just quotes: & < > ' " = `
            var value = "<b>bold</b> & 'quoted' \"text\" a=1 `tick`";
            Map<String, Object> context = Map.of("value", value);

            String result = mustacheParser.render(template, context);

            assertThat(result).isEqualTo("Content: " + value);
        }

        @Test
        @DisplayName("should keep JSON structure readable for the judge")
        void shouldKeepJsonStructureReadable() {
            String template = "INPUT:\n{{input}}";
            Map<String, Object> context = Map.of("input", "{\"input\":\"Who painted the Mona Lisa?\"}");

            String result = mustacheParser.render(template, context);

            assertThat(result).isEqualTo("INPUT:\n{\"input\":\"Who painted the Mona Lisa?\"}");
            assertThat(result).doesNotContain("&quot;");
        }

        @Test
        @DisplayName("should return empty string for null template")
        void shouldReturnEmptyStringForNullTemplate() {
            String result = mustacheParser.render(null, Map.of());

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("should throw on malformed template")
        void shouldThrowOnMalformedTemplate() {
            Map<String, Object> context = Map.of("name", "test");

            assertThatThrownBy(() -> mustacheParser.render(
                    "Hello {{name}} {{#section}} unclosed", context))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid Mustache template");
        }
    }
}