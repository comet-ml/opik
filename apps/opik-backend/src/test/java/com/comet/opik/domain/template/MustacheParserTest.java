package com.comet.opik.domain.template;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TemplateConfig;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

@DisplayName("MustacheParser Test")
class MustacheParserTest {

    private static final TemplateConfig TEMPLATE_CONFIG = TestConfigUtils.loadConfigTest().getTemplates();
    private static final int MAX_RENDERED_CHARS = TEMPLATE_CONFIG.maxRenderedChars();
    private static final String LIMIT_MESSAGE = "Rendered template exceeds max characters '%d'"
            .formatted(MAX_RENDERED_CHARS);

    private MustacheParser mustacheParser;

    @BeforeEach
    void setUp() {
        mustacheParser = new MustacheParser();
    }

    private String render(String template, Map<String, ?> context) {
        return mustacheParser.render(template, context, renderBudget());
    }

    private static RenderBudget renderBudget() {
        return new RenderBudget(MAX_RENDERED_CHARS);
    }

    private static String randomText(int length) {
        return RandomStringUtils.secure().nextAlphanumeric(length);
    }

    private static String randomName() {
        return "var%s".formatted(RandomStringUtils.secure().nextAlphabetic(8));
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

        String result = render(template, context);

        assertThat(result).isEqualTo("Hello John, you are 30 years old.");
    }

    @Test
    @DisplayName("should throw exception when rendering malformed template")
    void shouldThrowExceptionWhenRenderingMalformedTemplate() {
        String malformedTemplate = "Hello {{name}}, this is a malformed template with {{unclosed";
        Map<String, Object> context = Map.of("name", "John");

        assertThatThrownBy(() -> render(malformedTemplate, context))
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
                "{{=<% %>=}}Hello <%> banner.txt%> <%name%>",
                "Hello {{>*name}}"})
        @DisplayName("should reject templates that include other templates")
        void shouldRejectTemplatesThatIncludeOtherTemplates(String template) {
            Map<String, Object> context = Map.of("name", "banner.txt");

            assertThatThrownBy(() -> render(template, context))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Invalid Mustache template");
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
            String result = render(template, context);

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("should read nested maps and keys containing dots")
        void shouldReadNestedMapsAndKeysContainingDots() {
            String template = "{{user.name}}|{{input.question}}|{{user.missing}}";
            Map<String, Object> context = Map.of(
                    "user", Map.of("name", "John"),
                    "input.question", "Who?");

            String result = render(template, context);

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

            String result = render(template, context);

            assertThat(result).isEqualTo("a;b;x,y,nonemissingblankon John");
        }
    }

    @Nested
    class RenderBudgets {

        static Stream<Arguments> outputsWithinTheBudget() {
            var first = randomName();
            var second = randomName();
            var half = randomText(MAX_RENDERED_CHARS / 2);
            var otherHalf = randomText(MAX_RENDERED_CHARS / 2);
            return Stream.of(Arguments.of("{{%s}}{{%s}}".formatted(first, second),
                    Map.of(first, half, second, otherHalf), half + otherHalf));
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
            var twoTags = "{{%s}}{{%s}}".formatted(first, second);
            return Stream.of(
                    Arguments.of(twoTags, Map.of(first, half, second, randomText(MAX_RENDERED_CHARS / 2 + 1))),
                    Arguments.of(twoTags + "!", Map.of(first, half, second, randomText(MAX_RENDERED_CHARS / 2))));
        }

        @ParameterizedTest
        @MethodSource("outputsOverTheBudget")
        void renderRejectsOutputOverTheBudget(String template, Map<String, String> context) {
            assertThatThrownBy(() -> render(template, context))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(LIMIT_MESSAGE);
        }

        @Test
        void rendersShareTheRequestBudget() {
            var name = randomName();
            var context = Map.of(name, randomText(MAX_RENDERED_CHARS / 2 + 1));
            var budget = renderBudget();
            mustacheParser.render("{{%s}}".formatted(name), context, budget);

            assertThatThrownBy(() -> mustacheParser.render("{{%s}}".formatted(name), context, budget))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(LIMIT_MESSAGE);
        }
    }

    @Nested
    class MediaUrls {

        @ParameterizedTest
        @ValueSource(strings = {"{{%s}}", "{{{%s}}}", "{{& %s}}", "{{=<%% %%>=}}<%%%s%%>"})
        void singleVariableMediaUrlKeepsItsValueWhateverItsSize(String templateFormat) {
            var name = randomName();
            var value = "data:image/png;base64,%s".formatted(randomText(MAX_RENDERED_CHARS + 1));

            var actual = mustacheParser.renderMediaUrl(templateFormat.formatted(name), Map.of(name, value),
                    renderBudget());

            assertThat(actual).isEqualTo(value);
        }

        @Test
        void repeatedMediaValueCountsFromItsSecondUse() {
            var name = randomName();
            var context = Map.of(name, randomText(MAX_RENDERED_CHARS / 2 + 1));
            var template = "{{%s}}".formatted(name);
            var budget = renderBudget();
            mustacheParser.renderMediaUrl(template, context, budget);
            mustacheParser.renderMediaUrl(template, context, budget);

            assertThatThrownBy(() -> mustacheParser.renderMediaUrl(template, context, budget))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(LIMIT_MESSAGE);
        }

        @Test
        void templatedMediaUrlCountsAsText() {
            var name = randomName();
            var context = Map.of(name, randomText(MAX_RENDERED_CHARS / 2));
            var budget = renderBudget();
            mustacheParser.renderMediaUrl("https://cdn/{{%s}}".formatted(name), context, budget);

            assertThatThrownBy(() -> mustacheParser.renderMediaUrl("https://cdn/{{%s}}".formatted(name), context,
                    budget))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(LIMIT_MESSAGE);
        }

        static Stream<Arguments> mediaUrlsWithASection() {
            return Stream.of(
                    Arguments.of("{{#a}}https://cdn/{{/a}}{{image}}", "https://cdn/%s"),
                    Arguments.of("{{image}}{{#a}}?v=2{{/a}}", "%s?v=2"));
        }

        @ParameterizedTest
        @MethodSource("mediaUrlsWithASection")
        void mediaUrlWithASectionKeepsTheSectionOutput(String template, String expectedFormat) {
            var value = randomText(16);

            var actual = mustacheParser.renderMediaUrl(template, Map.of("a", "yes", "image", value), renderBudget());

            assertThat(actual).isEqualTo(expectedFormat.formatted(value));
        }

        static Stream<Arguments> singleVariableTemplates() {
            return Stream.of(
                    Arguments.of("{{image}}", Optional.of("image")),
                    Arguments.of("{{ image }}", Optional.of("image")),
                    Arguments.of("{{{image}}}", Optional.of("image")),
                    Arguments.of("{{& image}}", Optional.of("image")),
                    Arguments.of("{{=<% %>=}}<%image%>", Optional.of("image")),
                    Arguments.of("{{input.image}}", Optional.of("input.image")),
                    Arguments.of(" {{image}}", Optional.empty()),
                    Arguments.of("https://cdn/{{image}}", Optional.empty()),
                    Arguments.of("{{#image}}x{{/image}}", Optional.empty()),
                    Arguments.of("{{$image}}x{{/image}}", Optional.empty()),
                    Arguments.of("{{! note}}", Optional.empty()),
                    Arguments.of("{{a}}{{b}}", Optional.empty()),
                    Arguments.of("{{unclosed", Optional.empty()),
                    Arguments.of("{{! note}}{{image}}", Optional.of("image")),
                    Arguments.of("{{#a}}{{/a}}{{image}}", Optional.of("image")),
                    Arguments.of("{{=| |=}}|image|", Optional.of("image")),
                    Arguments.of("{{#a}}https://cdn/{{/a}}{{image}}", Optional.empty()),
                    Arguments.of("{{image}}{{#a}}?v=2{{/a}}", Optional.empty()),
                    Arguments.of("{{^a}}https://cdn/{{/a}}{{image}}", Optional.empty()),
                    Arguments.of("{{$b}}https://cdn/{{/b}}{{image}}", Optional.empty()),
                    Arguments.of("{{image}}{{>*p}}", Optional.empty()),
                    Arguments.of("{{>*p}}{{image}}", Optional.empty()));
        }

        @ParameterizedTest
        @MethodSource("singleVariableTemplates")
        void recognisesTemplatesMadeOfOneVariable(String template, Optional<String> expected) {
            assertThat(mustacheParser.singleVariableName(template)).isEqualTo(expected);
        }
    }

    @Nested
    class NestingDepth {

        static Stream<Arguments> delimiters() {
            return Stream.of(Arguments.of("", "{{", "}}"), Arguments.of("{{=<% %>=}}", "<%", "%>"));
        }

        private static String nested(String prefix, String open, String close, int depth) {
            return "%s%s%s%s".formatted(prefix, "%s#a%s".formatted(open, close).repeat(depth), "x",
                    "%s/a%s".formatted(open, close).repeat(depth));
        }

        @ParameterizedTest
        @MethodSource("delimiters")
        void rendersAtTheMaxDepth(String prefix, String open, String close) {
            var template = nested(prefix, open, close, NestingLimitedParser.MAX_NESTING_DEPTH);

            assertThat(render(template, Map.of("a", "yes"))).isEqualTo("x");
        }

        @ParameterizedTest
        @MethodSource("delimiters")
        void rejectsOneLevelDeeper(String prefix, String open, String close) {
            var template = nested(prefix, open, close, NestingLimitedParser.MAX_NESTING_DEPTH + 1);

            assertThatThrownBy(() -> render(template, Map.of("a", "yes")))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Invalid Mustache template");
            assertThat(mustacheParser.extractVariables(template)).isEmpty();
        }
    }

    @Nested
    class FailureReporting {

        private Logger logger;
        private ListAppender<ILoggingEvent> appender;

        @BeforeEach
        void attachAppender() {
            logger = (Logger) LoggerFactory.getLogger(MustacheParser.class);
            appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
        }

        @AfterEach
        void detachAppender() {
            logger.detachAppender(appender);
        }

        static Stream<Arguments> invalidTemplates() {
            return Stream.of(
                    Arguments.of("Hello {{> %s}}", "MustacheNotFoundException"),
                    Arguments.of("Hello {{#a}} {{/%s}}", "MustacheException"));
        }

        @ParameterizedTest
        @MethodSource("invalidTemplates")
        void shouldKeepTemplateTextOutOfLogsAndErrors(String templateFormat, String expectedErrorType) {
            var marker = "marker-%s".formatted(UUID.randomUUID());
            var template = templateFormat.formatted(marker);

            var thrown = catchThrowable(() -> render(template, Map.of()));
            mustacheParser.extractVariables(template);

            assertThat(thrown).isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid Mustache template");
            assertThat(ExceptionUtils.getStackTrace(thrown)).doesNotContain(marker);
            assertThat(ErrorMetricsResolver.errorType(thrown)).isEqualTo(expectedErrorType);
            assertThat(appender.list).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(marker)
                        .endsWith("error type '%s'".formatted(expectedErrorType));
                assertThat(event.getThrowableProxy()).isNotNull();
                assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain(marker);
            });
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

            String result = render(template, context);

            assertThat(result).isEqualTo("Content: " + value);
        }

        @Test
        @DisplayName("should keep JSON structure readable for the judge")
        void shouldKeepJsonStructureReadable() {
            String template = "INPUT:\n{{input}}";
            Map<String, Object> context = Map.of("input", "{\"input\":\"Who painted the Mona Lisa?\"}");

            String result = render(template, context);

            assertThat(result).isEqualTo("INPUT:\n{\"input\":\"Who painted the Mona Lisa?\"}");
            assertThat(result).doesNotContain("&quot;");
        }

        @Test
        @DisplayName("should return empty string for null template")
        void shouldReturnEmptyStringForNullTemplate() {
            String result = render(null, Map.of());

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("should throw on malformed template")
        void shouldThrowOnMalformedTemplate() {
            Map<String, Object> context = Map.of("name", "test");

            assertThatThrownBy(() -> render(
                    "Hello {{name}} {{#section}} unclosed", context))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Invalid Mustache template");
        }
    }
}