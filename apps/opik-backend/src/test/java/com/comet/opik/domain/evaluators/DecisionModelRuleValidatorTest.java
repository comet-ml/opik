package com.comet.opik.domain.evaluators;

import com.comet.opik.api.OpenRouterRegionResponse;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge.SpanLlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge.TraceThreadLlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateLlmAsJudge;
import com.comet.opik.api.evaluators.LlmAsJudgeMessage;
import com.comet.opik.api.evaluators.LlmAsJudgeMessageContent;
import com.comet.opik.api.evaluators.LlmAsJudgeModelApi;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.comet.opik.domain.LlmProviderApiKeyService;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterRegion;
import dev.langchain4j.data.message.ChatMessageType;
import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DecisionModelRuleValidatorTest {

    private static final String JEV_MODEL = "~typesafe/jev-latest";
    private static final String LUNA_MODEL = "gpt-6-luna";
    private static final String WORKSPACE_ID = "workspace-id";

    private static final LlmAsJudgeMessage USER_MESSAGE = LlmAsJudgeMessage.builder()
            .role(ChatMessageType.USER)
            .content("Question: {{question}}\nAnswer: {{answer}}")
            .build();
    private static final LlmAsJudgeOutputSchema BOOLEAN_SCORE = score("answer_relevant",
            LlmAsJudgeOutputSchemaType.BOOLEAN);
    private static final Map<String, String> VARIABLES = Map.of(
            "question", "input.question", "answer", "output.answer");

    private final LlmProviderApiKeyService llmProviderApiKeyService = mock(LlmProviderApiKeyService.class);
    private final DecisionModelRuleValidator validator = new DecisionModelRuleValidator(llmProviderApiKeyService);

    @BeforeEach
    void setUp() {
        servesEveryDecisionModel();
    }

    @Test
    void acceptsValidTraceAndSpanRules() {
        assertThatCode(() -> validator.validate(traceRule(code(JEV_MODEL, List.of(USER_MESSAGE),
                VARIABLES, List.of(BOOLEAN_SCORE, score("answer_correct", LlmAsJudgeOutputSchemaType.BOOLEAN)))),
                WORKSPACE_ID))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(AutomationRuleEvaluatorSpanLlmAsJudge.builder()
                .name("rule")
                .code(SpanLlmAsJudgeCode.builder()
                        .model(model(JEV_MODEL))
                        .messages(List.of(USER_MESSAGE))
                        .variables(VARIABLES)
                        .schema(List.of(BOOLEAN_SCORE))
                        .build())
                .build(), WORKSPACE_ID))
                .doesNotThrowAnyException();
    }

    @Test
    void ignoresRulesOnChatModels() {
        // Numeric score and two messages: invalid for Jev, fine for a chat model.
        var code = code("gpt-4o", List.of(USER_MESSAGE, USER_MESSAGE), VARIABLES,
                List.of(score("quality", LlmAsJudgeOutputSchemaType.DOUBLE)));

        assertThatCode(() -> validator.validate(traceRule(code), WORKSPACE_ID)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void rejectsRulesJevCantRun(String description, LlmAsJudgeCode code, String expectedMessage) {
        assertThatThrownBy(() -> validator.validate(traceRule(code), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining(expectedMessage);
        // Updates go through the same checks.
        assertThatThrownBy(() -> validator.validate(AutomationRuleEvaluatorUpdateLlmAsJudge.builder()
                .name("rule")
                .code(code)
                .build(), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining(expectedMessage);
    }

    static Stream<Arguments> rejectsRulesJevCantRun() {
        var systemMessage = LlmAsJudgeMessage.builder().role(ChatMessageType.SYSTEM).content("Be strict").build();
        var imageMessage = LlmAsJudgeMessage.builder()
                .role(ChatMessageType.USER)
                .contentArray(List.of(
                        LlmAsJudgeMessageContent.builder().type("text").text("Describe").build(),
                        LlmAsJudgeMessageContent.builder().type("image_url").build()))
                .build();
        var traceMessage = LlmAsJudgeMessage.builder().role(ChatMessageType.USER).content("{{trace}}").build();
        return Stream.of(
                Arguments.of("no scores", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of()),
                        "at least one score"),
                Arguments.of("numeric score", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(BOOLEAN_SCORE, score("quality", LlmAsJudgeOutputSchemaType.INTEGER))),
                        "only support Boolean and categorical scores, score 'quality'"),
                Arguments.of("one category", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(categorical("topic", "billing"))), "need 2 to 50 categories, score 'topic'"),
                Arguments.of("too many categories", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(categorical("topic", IntStream.rangeClosed(0, DecisionModelRuleValidator.MAX_CATEGORIES)
                                .mapToObj(i -> "c" + i).toArray(String[]::new)))),
                        "need 2 to 50 categories, score 'topic'"),
                Arguments.of("blank category", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(categorical("topic", "billing", " "))), "must not be blank, score 'topic'"),
                Arguments.of("repeated category", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(categorical("topic", "billing", "billing"))), "must be unique, score 'topic'"),
                Arguments.of("reserved category", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES,
                        List.of(categorical("topic", "billing", "suite_assertion"))), "is reserved, score 'topic'"),
                Arguments.of("system message", code(JEV_MODEL, List.of(systemMessage, USER_MESSAGE), VARIABLES,
                        List.of(BOOLEAN_SCORE)), "exactly one user message"),
                Arguments.of("system message only", code(JEV_MODEL, List.of(systemMessage), VARIABLES,
                        List.of(BOOLEAN_SCORE)), "exactly one user message"),
                Arguments.of("image content", code(JEV_MODEL, List.of(imageMessage), VARIABLES,
                        List.of(BOOLEAN_SCORE)), "only accept text messages"),
                Arguments.of("{{trace}} variable", code(JEV_MODEL, List.of(traceMessage), Map.of(),
                        List.of(BOOLEAN_SCORE)), "'{{trace}}' variable"),
                Arguments.of("spend budget", code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE))
                        .toBuilder().maxCostUsd(new BigDecimal("0.05")).build(), "don't support a spend budget"));
    }

    @Test
    void acceptsCategoricalScoresOnDecisionsModelsOnly() {
        var schema = List.of(BOOLEAN_SCORE, categorical("topic", "billing", "technical", "other"));
        var chatCode = code("gpt-4o", List.of(USER_MESSAGE), VARIABLES, schema);
        var chatThreadRule = AutomationRuleEvaluatorTraceThreadLlmAsJudge.builder()
                .name("rule")
                .code(TraceThreadLlmAsJudgeCode.builder()
                        .model(model("gpt-4o"))
                        .messages(List.of(USER_MESSAGE))
                        .schema(schema)
                        .build())
                .build();

        assertThatCode(() -> validator.validate(traceRule(code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, schema)),
                WORKSPACE_ID)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(traceRule(chatCode), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Categorical scores need a decisions model, score 'topic'");
        assertThatThrownBy(() -> validator.validate(chatThreadRule, WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Categorical scores need a decisions model, score 'topic'");
    }

    @Test
    void rejectsThreadRules() {
        var rule = AutomationRuleEvaluatorTraceThreadLlmAsJudge.builder()
                .name("rule")
                .code(TraceThreadLlmAsJudgeCode.builder()
                        .model(model(JEV_MODEL))
                        .messages(List.of(USER_MESSAGE))
                        .schema(List.of(BOOLEAN_SCORE))
                        .build())
                .build();

        assertThatThrownBy(() -> validator.validate(rule, WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Thread rules don't support decisions models");
    }

    @ParameterizedTest(name = "{0}, api {1}")
    @MethodSource
    void acceptsValidDecisionsRules(String model, LlmAsJudgeModelApi api) {
        var code = code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE)).toBuilder()
                .model(LlmAsJudgeModelParameters.builder().name(model).api(api).build())
                .build();

        assertThatCode(() -> validator.validate(traceRule(code), WORKSPACE_ID)).doesNotThrowAnyException();
    }

    static Stream<Arguments> acceptsValidDecisionsRules() {
        return Stream.of(
                Arguments.of(JEV_MODEL, null),
                Arguments.of(JEV_MODEL, LlmAsJudgeModelApi.DECISIONS),
                Arguments.of(LUNA_MODEL, LlmAsJudgeModelApi.DECISIONS));
    }

    @Test
    void checksGpt6LunaRulesOnlyWhenTheyAskForTheDecisionsApi() {
        // Numeric score: invalid for a decisions model, fine for a chat judge.
        var chatCode = code(LUNA_MODEL, List.of(USER_MESSAGE), VARIABLES,
                List.of(score("quality", LlmAsJudgeOutputSchemaType.DOUBLE)));
        var decisionsCode = chatCode.toBuilder().model(decisionsModel(LUNA_MODEL)).build();

        assertThatCode(() -> validator.validate(traceRule(chatCode), WORKSPACE_ID)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(traceRule(decisionsCode), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("only support Boolean and categorical scores, score 'quality'");
    }

    @Test
    void rejectsTheDecisionsApiOnAModelWithoutOne() {
        var traceRule = traceRule(code("gpt-4o", List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE))
                .toBuilder()
                .model(decisionsModel("gpt-4o"))
                .build());
        var threadRule = threadRule(decisionsModel("gpt-4o"));

        assertThatThrownBy(() -> validator.validate(traceRule, WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Model 'gpt-4o' has no Decisions API");
        assertThatThrownBy(() -> validator.validate(threadRule, WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Model 'gpt-4o' has no Decisions API");
    }

    @Test
    void rejectsGpt6LunaThreadRulesOnTheDecisionsApi() {
        assertThatCode(() -> validator.validate(threadRule(model(LUNA_MODEL)), WORKSPACE_ID))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(threadRule(decisionsModel(LUNA_MODEL)), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Thread rules don't support decisions models");
    }

    @Test
    void rejectsEnabledRulesOnAJevTheRegionDoesNotServe() {
        doesNotServeJevIn(OpenRouterRegion.EU);
        var code = code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE));

        assertThatThrownBy(() -> validator.validate(traceRule(code), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("TypeSafe Jev is not available in OpenRouter's EU region (OpenRouter serves it only on"
                        + " openrouter.ai), so this rule needs another model");
        assertThatThrownBy(() -> validator.validate(AutomationRuleEvaluatorUpdateLlmAsJudge.builder()
                .name("rule")
                .code(code)
                .build(), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("OpenRouter's EU region");
        assertThatThrownBy(() -> validator.validate(AutomationRuleEvaluatorSpanLlmAsJudge.builder()
                .name("rule")
                .code(SpanLlmAsJudgeCode.builder()
                        .model(model(JEV_MODEL))
                        .messages(List.of(USER_MESSAGE))
                        .variables(VARIABLES)
                        .schema(List.of(BOOLEAN_SCORE))
                        .build())
                .build(), WORKSPACE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("OpenRouter's EU region");
    }

    @Test
    void acceptsDisabledRulesOnAJevTheRegionDoesNotServe() {
        doesNotServeJevIn(OpenRouterRegion.US);
        var code = code(JEV_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE));

        assertThatCode(() -> validator.validate(traceRule(code).toBuilder().enabled(false).build(), WORKSPACE_ID))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(AutomationRuleEvaluatorUpdateLlmAsJudge.builder()
                .name("rule")
                .code(code)
                .enabled(false)
                .build(), WORKSPACE_ID))
                .doesNotThrowAnyException();
    }

    @Test
    void doesNotLookUpTheOpenRouterRegionForOtherModels() {
        doesNotServeJevIn(OpenRouterRegion.EU);
        var lunaCode = code(LUNA_MODEL, List.of(USER_MESSAGE), VARIABLES, List.of(BOOLEAN_SCORE)).toBuilder()
                .model(decisionsModel(LUNA_MODEL))
                .build();

        assertThatCode(() -> validator.validate(traceRule(lunaCode), WORKSPACE_ID)).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(traceRule(code("gpt-4o", List.of(USER_MESSAGE), VARIABLES,
                List.of(BOOLEAN_SCORE))), WORKSPACE_ID)).doesNotThrowAnyException();
        verifyNoInteractions(llmProviderApiKeyService);
    }

    private void servesEveryDecisionModel() {
        when(llmProviderApiKeyService.getOpenRouterRegion(WORKSPACE_ID)).thenReturn(OpenRouterRegionResponse.builder()
                .region(OpenRouterRegion.GLOBAL)
                .unavailableDecisionModels(List.of())
                .build());
    }

    private void doesNotServeJevIn(OpenRouterRegion region) {
        when(llmProviderApiKeyService.getOpenRouterRegion(WORKSPACE_ID)).thenReturn(OpenRouterRegionResponse.builder()
                .region(region)
                .unavailableDecisionModels(List.of(OpenRouterRegionResponse.UnavailableDecisionModel.builder()
                        .model(JEV_MODEL)
                        .region(region)
                        .build()))
                .build());
    }

    private static AutomationRuleEvaluatorTraceThreadLlmAsJudge threadRule(LlmAsJudgeModelParameters model) {
        return AutomationRuleEvaluatorTraceThreadLlmAsJudge.builder()
                .name("rule")
                .code(TraceThreadLlmAsJudgeCode.builder()
                        .model(model)
                        .messages(List.of(USER_MESSAGE))
                        .schema(List.of(BOOLEAN_SCORE))
                        .build())
                .build();
    }

    private static LlmAsJudgeModelParameters decisionsModel(String name) {
        return LlmAsJudgeModelParameters.builder().name(name).api(LlmAsJudgeModelApi.DECISIONS).build();
    }

    private static AutomationRuleEvaluatorLlmAsJudge traceRule(LlmAsJudgeCode code) {
        return AutomationRuleEvaluatorLlmAsJudge.builder()
                .name("rule")
                .code(code)
                .build();
    }

    private static LlmAsJudgeCode code(String model, List<LlmAsJudgeMessage> messages,
            Map<String, String> variables, List<LlmAsJudgeOutputSchema> schema) {
        return LlmAsJudgeCode.builder()
                .model(model(model))
                .messages(messages)
                .variables(variables)
                .schema(schema)
                .build();
    }

    private static LlmAsJudgeModelParameters model(String name) {
        return LlmAsJudgeModelParameters.builder().name(name).build();
    }

    private static LlmAsJudgeOutputSchema categorical(String name, String... categories) {
        return score(name, LlmAsJudgeOutputSchemaType.CATEGORICAL).toBuilder()
                .categories(Arrays.stream(categories)
                        .map(category -> LlmAsJudgeOutputSchema.Category.builder().name(category).build())
                        .toList())
                .build();
    }

    private static LlmAsJudgeOutputSchema score(String name, LlmAsJudgeOutputSchemaType type) {
        return LlmAsJudgeOutputSchema.builder()
                .name(name)
                .type(type)
                .description("Is it " + name + "?")
                .build();
    }
}
