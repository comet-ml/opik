package com.comet.opik.domain.template;

import com.comet.opik.TestConfigUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PythonTemplateParser Test")
class PythonTemplateParserTest {

    private static final int MAX_RENDERED_CHARS = TestConfigUtils.loadConfigTest().getTemplates()
            .maxRenderedChars();

    private PythonTemplateParser parser;

    @BeforeEach
    void setUp() {
        parser = new PythonTemplateParser();
    }

    private String render(String template, Map<String, ?> context) {
        return parser.render(template, context, new RenderBudget(MAX_RENDERED_CHARS));
    }

    @Test
    @DisplayName("should extract variables from valid template")
    void extractVariables() {
        String template = "Hello {name}, you are {age} years old and live in {city}.";

        Set<String> variables = parser.extractVariables(template);

        assertThat(variables).containsExactlyInAnyOrder("name", "age", "city");
    }

    @Test
    @DisplayName("should return empty set for template without variables")
    void extractVariablesWhenNoVariablesReturnsEmptySet() {
        String template = "Hello world, this is a simple text without variables.";

        Set<String> variables = parser.extractVariables(template);

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should ignore escaped braces (Python {{literal}})")
    void extractVariablesWhenEscapedBracesIgnoresThem() {
        String template = "Use {{literal}} braces and {actual_var} here.";

        Set<String> variables = parser.extractVariables(template);

        assertThat(variables).containsExactly("actual_var");
    }

    @Test
    @DisplayName("should handle null template")
    void extractVariablesWhenNullReturnsEmptySet() {
        Set<String> variables = parser.extractVariables(null);

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should handle empty template")
    void extractVariablesWhenEmptyReturnsEmptySet() {
        Set<String> variables = parser.extractVariables("");

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should handle blank template")
    void extractVariablesWhenBlankReturnsEmptySet() {
        Set<String> variables = parser.extractVariables("   ");

        assertThat(variables).isEmpty();
    }

    @Test
    @DisplayName("should deduplicate repeated variables")
    void extractVariablesWhenDuplicatesReturnsUniqueSet() {
        String template = "{name} said hello to {name} and {other}.";

        Set<String> variables = parser.extractVariables(template);

        assertThat(variables).containsExactlyInAnyOrder("name", "other");
    }

    @Test
    @DisplayName("should render template with context values")
    void render() {
        String template = "Hello {name}, you are {age} years old.";
        Map<String, Object> context = Map.of("name", "John", "age", 30);

        String result = render(template, context);

        assertThat(result).isEqualTo("Hello John, you are 30 years old.");
    }

    @Test
    @DisplayName("should keep original placeholder when variable not in context")
    void renderWhenMissingVariableKeepsPlaceholder() {
        String template = "Hello {name}, you live in {city}.";
        Map<String, Object> context = Map.of("name", "John");

        String result = render(template, context);

        assertThat(result).isEqualTo("Hello John, you live in {city}.");
    }

    @Test
    @DisplayName("should return empty string for null template")
    void renderWhenNullReturnsEmptyString() {
        String result = render(null, Map.of());

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("should preserve escaped braces in rendered output")
    void renderWhenEscapedBracesPreservesThem() {
        String template = "Use {{literal}} and {var} here.";
        Map<String, Object> context = Map.of("var", "value");

        String result = render(template, context);

        assertThat(result).isEqualTo("Use {{literal}} and value here.");
    }

    @Test
    @DisplayName("should handle template with no variables")
    void renderWhenNoVariablesReturnsOriginal() {
        String template = "Just plain text.";

        String result = render(template, Map.of());

        assertThat(result).isEqualTo("Just plain text.");
    }

    @Test
    @DisplayName("should handle special regex characters in replacement values")
    void renderWhenSpecialCharsInValueHandlesCorrectly() {
        String template = "Result: {value}";
        Map<String, Object> context = Map.of("value", "$100 & <tag>");

        String result = render(template, context);

        assertThat(result).isEqualTo("Result: $100 & <tag>");
    }

    @Test
    @DisplayName("should handle null context safely and preserve placeholders")
    void renderWhenNullContextPreservesPlaceholders() {
        String template = "Hello {name}, you live in {city}.";

        String result = render(template, null);

        assertThat(result).isEqualTo("Hello {name}, you live in {city}.");
    }

    static Stream<Arguments> outputsWithinTheBudget() {
        var first = randomName();
        var second = randomName();
        var half = randomText(MAX_RENDERED_CHARS / 2);
        var otherHalf = randomText(MAX_RENDERED_CHARS / 2);
        return Stream.of(Arguments.of("{%s}{%s}".formatted(first, second), Map.of(first, half, second, otherHalf),
                half + otherHalf));
    }

    @ParameterizedTest
    @MethodSource("outputsWithinTheBudget")
    void renderWritesOutputUpToTheBudget(String template, Map<String, String> context, String expected) {
        assertThat(render(template, context)).isEqualTo(expected);
    }

    static Stream<Arguments> outputsOverTheBudget() {
        var first = randomName();
        var second = randomName();
        var half = randomText(MAX_RENDERED_CHARS / 2);
        var twoTags = "{%s}{%s}".formatted(first, second);
        return Stream.of(
                Arguments.of(twoTags, Map.of(first, half, second, randomText(MAX_RENDERED_CHARS / 2 + 1))),
                Arguments.of(twoTags + "!", Map.of(first, half, second, randomText(MAX_RENDERED_CHARS / 2))));
    }

    @ParameterizedTest
    @MethodSource("outputsOverTheBudget")
    void renderRejectsOutputOverTheBudget(String template, Map<String, String> context) {
        assertThatThrownBy(() -> render(template, context))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("Rendered template exceeds max characters '%d'".formatted(MAX_RENDERED_CHARS));
    }

    private static String randomName() {
        return "var%s".formatted(RandomStringUtils.secure().nextAlphabetic(8));
    }

    private static String randomText(int length) {
        return RandomStringUtils.secure().nextAlphanumeric(length);
    }
}
