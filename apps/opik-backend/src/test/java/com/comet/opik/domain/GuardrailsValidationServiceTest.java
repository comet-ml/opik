package com.comet.opik.domain;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.GuardrailsValidationRequest;
import com.comet.opik.api.GuardrailsValidationRequest.ValidationDescriptor;
import com.comet.opik.api.GuardrailsValidationResponse;
import com.comet.opik.api.GuardrailsValidationResponse.ValidationResult;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.inference.Answer;
import com.comet.opik.infrastructure.inference.DecideRequest;
import com.comet.opik.infrastructure.inference.DecideResponse;
import com.comet.opik.infrastructure.inference.InferenceClient;
import com.comet.opik.infrastructure.inference.InferenceException;
import com.comet.opik.infrastructure.inference.Question;
import com.comet.opik.utils.JsonUtils;
import io.dropwizard.util.Duration;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GuardrailsValidationServiceTest {

    private static final String WORKSPACE_ID = "workspace-1";
    private static final String TEXT = "My email is a@b.c";

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final InferenceClient inference = Mockito.mock(InferenceClient.class);
    private final GuardrailModelService models = Mockito.mock(GuardrailModelService.class);
    private OpikConfiguration configuration;
    private GuardrailsValidationServiceImpl service;

    @BeforeEach
    void setUp() {
        configuration = new OpikConfiguration();
        // The thresholds default in config.yml alone: config-test.yml mirrors them.
        configuration.setGuardrails(TestConfigUtils.loadConfigTest().getGuardrails());
        configuration.setInference(TestConfigUtils.loadConfigTest().getInference());
        var realtime = configuration.getInference().getRealtime();
        realtime.setDecideDeadline(Duration.milliseconds(RandomUtils.secure().randomLong(1, 5_001)));
        realtime.setDecideMargin(Duration.milliseconds(RandomUtils.secure().randomLong(0, 5_001)));
        configuration.getServiceToggles().setGuardrailsFineTuningEnabled(true);
        service = new GuardrailsValidationServiceImpl(inference, models, configuration,
                new FeatureFlags(configuration));
    }

    @Test
    void promptRuleAsksThePromptAsItIsAndAppliesTheThreshold() {
        var request = request(
                descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"prompt\":\"  Does the text promise a refund?  \"}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(
                "0.custom", noul(0.5),
                "1.injection", noul(0.1)))));

        var response = validate(request);

        assertThat(response.validationPassed()).isFalse();
        var custom = response.validations().get(0);
        assertThat(custom.type()).isEqualTo(GuardrailType.CUSTOM_CLASSIFIER);
        // At the threshold fails, as for the other yes/no checks.
        assertThat(custom.validationPassed()).isFalse();
        assertThat(custom.error()).isNull();
        assertThat(custom.validationConfig()).isEqualTo(request.validations().get(0).config());
        assertThat(custom.validationDetails().path("score").asDouble()).isEqualTo(0.5);
        assertThat(response.validations().get(1).validationPassed()).isTrue();

        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        assertThat(captor.getValue().questions().keySet()).containsExactly("0.custom", "1.injection");
        assertThat(captor.getValue().questions().get("0.custom"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class, question -> {
                    assertThat(question.instructions().asText()).isEqualTo("Does the text promise a refund?");
                    assertThat(question.criteria()).isNull();
                });
        verifyNoInteractions(models);
    }

    @Test
    void promptRuleJustBelowTheThresholdPasses() {
        var request = request(descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"prompt\":\"Is this spam?\"}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of("0.custom", noul(0.49)))));

        var response = validate(request);

        assertThat(response.validationPassed()).isTrue();
        assertThat(response.validations().getFirst().validationDetails().path("score").asDouble()).isEqualTo(0.49);
    }

    // A model rule is fine-tuning, which the deployment can have off: refused before the model is looked up.
    @Test
    void modelRuleNeedsTheFineTuningToggle() {
        configuration.getServiceToggles().setGuardrailsFineTuningEnabled(false);
        var request = request(descriptor(GuardrailType.CUSTOM_CLASSIFIER,
                "{\"model_id\":\"%s\"}".formatted(ID_GENERATOR.generateId())));

        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Guardrail fine-tuning is not enabled");
        verifyNoInteractions(inference, models);
    }

    // The model is read from the models cache, never MySQL, and only a usable one reaches the check.
    @Test
    void modelRuleNeedsAUsableModelOfTheWorkspace() {
        var modelId = ID_GENERATOR.generateId();
        var request = request(
                descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId)),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        when(models.findForCheck(WORKSPACE_ID, modelId)).thenReturn(null);
        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Guardrail model not found in the workspace, field 'validations[0].config.model_id'");

        when(models.findForCheck(WORKSPACE_ID, modelId))
                .thenReturn(
                        GuardrailModelCheck.builder().id(modelId).prompt("Does the text promise a refund?").build());
        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(
                        "Guardrail model has no completed training run yet, field 'validations[0].config.model_id'");

        verifyNoInteractions(inference);
    }

    // A models cache entry from before the adapter's folder was part of it names a serving run and no folder: it is
    // read again, once, rather than answered with a half-named model.
    @Test
    void modelRuleRereadsACachedEntryWithoutTheAdapterFolder() {
        var modelId = ID_GENERATOR.generateId();
        var runId = ID_GENERATOR.generateId();
        var adapterUri = "s3://test-bucket/guardrails/adapters/%s/".formatted(runId);
        var stale = GuardrailModelCheck.builder().id(modelId).prompt("Does the text promise a refund?")
                .servingRunId(runId).build();
        when(models.findForCheck(WORKSPACE_ID, modelId))
                .thenReturn(stale, stale.toBuilder().servingAdapterUri(adapterUri).build());
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of("0.custom", noul(0.2)))));

        validate(request(descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId))));

        verify(models).evictCheck(WORKSPACE_ID, modelId);
        verify(models, times(2)).findForCheck(WORKSPACE_ID, modelId);
        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        assertThat(((Question.NoulQuestion) captor.getValue().questions().get("0.custom")).fineTunedModel())
                .isEqualTo(Question.FineTunedModel.builder().runId(runId).outputUri(adapterUri).build());
    }

    // The model rule is the model's prompt as a noul question, answered by its serving run, in the same call as the
    // other checks, and judged like the prompt rule.
    @Test
    void modelRuleAsksTheModelsPromptThroughItsServingRun() {
        var modelId = ID_GENERATOR.generateId();
        var runId = ID_GENERATOR.generateId();
        when(models.findForCheck(WORKSPACE_ID, modelId))
                .thenReturn(GuardrailModelCheck.builder()
                        .id(modelId)
                        .prompt("Does the text promise a refund?")
                        .servingRunId(runId)
                        .servingAdapterUri("s3://test-bucket/guardrails/adapters/%s/".formatted(runId))
                        .build());
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(
                "0.custom", noul(0.8),
                "1.injection", noul(0.1)))));
        var request = request(
                descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId)),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));

        var response = validate(request);

        assertThat(response.validationPassed()).isFalse();
        var custom = response.validations().getFirst();
        assertThat(custom.type()).isEqualTo(GuardrailType.CUSTOM_CLASSIFIER);
        assertThat(custom.validationPassed()).isFalse();
        assertThat(custom.validationConfig()).isEqualTo(request.validations().getFirst().config());
        assertThat(custom.validationDetails().path("score").asDouble()).isEqualTo(0.8);
        assertThat(custom.validationDetails().path("run_id").asText()).isEqualTo(runId.toString());
        assertThat(response.validations().getLast().validationPassed()).isTrue();

        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        assertThat(captor.getValue().questions().keySet()).containsExactly("0.custom", "1.injection");
        assertThat(captor.getValue().questions().get("0.custom"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class, question -> {
                    assertThat(question.instructions().asText()).isEqualTo("Does the text promise a refund?");
                    assertThat(question.criteria()).isNull();
                    assertThat(question.fineTunedModel())
                            .isEqualTo(Question.FineTunedModel.builder()
                                    .runId(runId)
                                    .outputUri("s3://test-bucket/guardrails/adapters/%s/".formatted(runId))
                                    .build());
                });
        assertThat(captor.getValue().questions().get("1.injection"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class,
                        question -> assertThat(question.fineTunedModel()).isNull());
    }

    // A cell that serves no fine-tuned models, or has no model at the run's folder, refuses the question as an
    // invalid_request naming the field: the request fails closed with that reason, not the generic one.
    @Test
    void modelRuleRefusedByTheCellFailsClosedWithTheReason() {
        var modelId = ID_GENERATOR.generateId();
        when(models.findForCheck(WORKSPACE_ID, modelId))
                .thenReturn(GuardrailModelCheck.builder()
                        .id(modelId)
                        .prompt("Does the text promise a refund?")
                        .servingRunId(ID_GENERATOR.generateId())
                        .servingAdapterUri("s3://test-bucket/guardrails/adapters/x/")
                        .build());
        var refusal = Mockito.mock(InferenceException.class);
        when(refusal.getCode()).thenReturn("invalid_request");
        when(refusal.getServiceMessage())
                .thenReturn("questions.0.custom.fine_tuned_model: this cell does not serve fine-tuned models yet");
        when(inference.decide(any(), any())).thenReturn(Mono.error(refusal));
        var request = request(descriptor(GuardrailType.CUSTOM_CLASSIFIER, "{\"model_id\":\"%s\"}".formatted(modelId)));

        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.MODEL_CHECKS_UNAVAILABLE_MESSAGE)
                .hasCause(refusal);
    }

    // Any other refusal, a code opik-inference marks as not retryable, says a retry will not help either, without the
    // model wording; an outage, a retryable code, keeps the message that says to retry.
    @Test
    void refusalAndOutageFailClosedWithTheirOwnMessages() {
        var request = request(descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        var refusal = Mockito.mock(InferenceException.class);
        when(refusal.getCode()).thenReturn("input_too_long");
        when(inference.decide(any(), any())).thenReturn(Mono.error(refusal));
        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.REFUSED_MESSAGE)
                .hasCause(refusal);

        var outage = Mockito.mock(InferenceException.class);
        when(outage.getCode()).thenReturn("overloaded");
        when(outage.isRetryable()).thenReturn(true);
        when(inference.decide(any(), any())).thenReturn(Mono.error(outage));
        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.UNAVAILABLE_MESSAGE)
                .hasCause(outage);

        // The client marks a call that ran out of time as not retryable, but it is no refusal: retry later.
        var timeout = Mockito.mock(InferenceException.class);
        when(timeout.getCode()).thenReturn(InferenceException.OUT_OF_TIME);
        when(timeout.isOutOfTime()).thenReturn(true);
        when(inference.decide(any(), any())).thenReturn(Mono.error(timeout));
        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.UNAVAILABLE_MESSAGE)
                .hasCause(timeout);
    }

    static Stream<Arguments> rejectedCustomClassifierConfigs() {
        return Stream.of(
                Arguments.of("neither a prompt nor a model", "{}",
                        "validations[0].config needs prompt or model_id"),
                Arguments.of("both a prompt and a model",
                        "{\"prompt\":\"Is this spam?\",\"model_id\":\"%s\"}".formatted(ID_GENERATOR.generateId()),
                        "validations[0].config needs prompt or model_id, not both"),
                Arguments.of("a blank prompt", "{\"prompt\":\"  \"}",
                        "validations[0].config.prompt must be a non-blank string"),
                Arguments.of("a prompt that is not a string", "{\"prompt\":[\"Is this spam?\"]}",
                        "validations[0].config.prompt must be a non-blank string"),
                Arguments.of("a prompt over the length limit", "{\"prompt\":\"" + "p".repeat(10_001) + "\"}",
                        "validations[0].config.prompt cannot exceed 10,000 characters"),
                Arguments.of("a model id that is not a UUID", "{\"model_id\":\"the-model\"}",
                        "validations[0].config.model_id must be a UUID"),
                Arguments.of("a key the rule does not take", "{\"prompt\":\"Is this spam?\",\"language\":\"en\"}",
                        "Custom classifier config has unsupported keys, config 'validations[0].config', keys 'language'"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedCustomClassifierConfigs")
    void customClassifierConfigIsRejected(String scenario, String config, String expectedMessage) {
        assertThatThrownBy(() -> validate(request(descriptor(GuardrailType.CUSTOM_CLASSIFIER, config))))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(expectedMessage);
        verifyNoInteractions(inference, models);
    }

    @Test
    void oneCallCarriesEveryQuestionAndAppliesTheThresholds() {
        var request = request(
                descriptor(GuardrailType.PII,
                        "{\"entities\":[\"EMAIL_ADDRESS\",\"PHONE_NUMBER\"],\"language\":\"en\"}"),
                descriptor(GuardrailType.TOPIC,
                        "{\"allowed_topics\":[\"billing\",\"shipping\"],\"restricted_topics\":[\"legal advice\"]}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(
                "0.pii.EMAIL_ADDRESS", noul(0.97),
                "0.pii.PHONE_NUMBER", noul(0.02),
                "1.topic.restricted", choice(Map.of("legal advice", 0.1, "none of these", 0.9)),
                "1.topic.allowed", choice(Map.of("billing", 0.65, "shipping", 0.05, "none of these", 0.3)),
                "2.injection", noul(0.12)))));

        var before = Instant.now();
        var response = validate(request);
        var after = Instant.now();

        assertThat(response.validationPassed()).isFalse();
        assertThat(response.validations()).hasSize(3);

        var pii = response.validations().get(0);
        assertThat(pii.validationPassed()).isFalse();
        assertThat(pii.type()).isEqualTo(GuardrailType.PII);
        assertThat(pii.error()).isNull();
        assertThat(pii.validationConfig()).isEqualTo(request.validations().get(0).config());
        assertThat(pii.validationDetails().path("detected_entities").path("EMAIL_ADDRESS").get(0).path("score")
                .asDouble()).isEqualTo(0.97);
        assertThat(pii.validationDetails().path("detected_entities").has("PHONE_NUMBER")).isFalse();
        assertThat(pii.validationDetails().path("scores").path("PHONE_NUMBER").asDouble()).isEqualTo(0.02);

        var topic = response.validations().get(1);
        assertThat(topic.validationPassed()).isTrue();
        assertThat(topic.validationDetails().path("matched_allowed_topics").path("billing").asDouble())
                .isEqualTo(0.65);
        assertThat(topic.validationDetails().path("matched_allowed_topics").has("shipping")).isFalse();
        assertThat(topic.validationDetails().path("matched_restricted_topics").isEmpty()).isTrue();
        assertThat(topic.validationDetails().path("scores").path("shipping").asDouble()).isEqualTo(0.05);
        assertThat(topic.validationDetails().path("scores").path("legal advice").asDouble()).isEqualTo(0.1);

        var injection = response.validations().get(2);
        assertThat(injection.validationPassed()).isTrue();
        assertThat(injection.validationDetails().path("injection_score").asDouble()).isEqualTo(0.12);

        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        var deadline = ArgumentCaptor.forClass(Instant.class);
        verify(inference).decide(captor.capture(), deadline.capture());
        var sent = captor.getValue();
        assertThat(sent.orgId()).isEqualTo(WORKSPACE_ID);
        assertThat(sent.state().asText()).isEqualTo(TEXT);
        assertThat(sent.lane()).isEqualTo(DecideRequest.REALTIME_LANE);
        // inference.realtime.decideDeadline, and decideMargin more for the client.
        var realtime = configuration.getInference().getRealtime();
        assertThat(sent.deadlineMs()).isEqualTo(realtime.getDecideDeadline().toMilliseconds());
        var wait = realtime.getDecideDeadline().toJavaDuration().plus(realtime.getDecideMargin().toJavaDuration());
        assertThat(deadline.getValue()).isBetween(before.plus(wait), after.plus(wait));
        var questions = sent.questions();
        assertThat(questions.keySet()).containsExactly(
                "0.pii.EMAIL_ADDRESS", "0.pii.PHONE_NUMBER", "1.topic.restricted", "1.topic.allowed", "2.injection");
        assertThat(questions.get("0.pii.EMAIL_ADDRESS"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class, question -> assertThat(
                        question.instructions().asText()).isEqualTo("Does this text contain an email address?"));
        assertThat(questions.get("1.topic.allowed"))
                .isInstanceOfSatisfying(Question.ChoiceQuestion.class, question -> assertThat(
                        question.criteria().keySet())
                        .containsExactly("billing", "shipping", GuardrailQuestions.NONE_OF_THESE));
        assertThat(questions.get("1.topic.restricted"))
                .isInstanceOfSatisfying(Question.ChoiceQuestion.class, question -> assertThat(
                        question.criteria().keySet())
                        .containsExactly("legal advice", GuardrailQuestions.NONE_OF_THESE));
        assertThat(questions.get("2.injection").instructions().asText())
                .isEqualTo(GuardrailQuestions.INJECTION_QUESTION);
    }

    @Test
    void restrictedTopicMatchAndMissingAllowedTopicBothFail() {
        var request = request(
                descriptor(GuardrailType.TOPIC, "{\"restricted_topics\":[\"legal advice\"]}"),
                descriptor(GuardrailType.TOPIC, "{\"allowed_topics\":[\"billing\"]}"),
                descriptor(GuardrailType.TOPIC,
                        "{\"allowed_topics\":[\"billing\"],\"restricted_topics\":[\"legal advice\"]}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(
                "0.topic.restricted", choice(Map.of("legal advice", 0.4, "none of these", 0.6)),
                "1.topic.allowed", choice(Map.of("billing", 0.1, "none of these", 0.9)),
                "2.topic.restricted", choice(Map.of("legal advice", 0.05, "none of these", 0.95)),
                "2.topic.allowed", choice(Map.of("billing", 0.2, "none of these", 0.8))))));

        var response = validate(request);

        assertThat(response.validationPassed()).isFalse();
        assertThat(response.validations()).extracting(ValidationResult::validationPassed)
                .containsExactly(false, false, false);
        assertThat(response.validations().get(2).validationDetails().path("matched_allowed_topics").isEmpty())
                .isTrue();
    }

    static Stream<Arguments> rejectedTopicConfigs() {
        return Stream.of(
                Arguments.of("no topic in either list", "{\"allowed_topics\":[]}",
                        "validations[0].config needs allowed_topics or restricted_topics"),
                Arguments.of("a topic in both lists, ignoring case",
                        "{\"allowed_topics\":[\"Billing\"],\"restricted_topics\":[\"billing\"]}",
                        "validations[0].config has 'Billing' in both allowed_topics and restricted_topics"),
                Arguments.of("a topic in both lists, ignoring case with a dotless i",
                        "{\"allowed_topics\":[\"Işık\"],\"restricted_topics\":[\"IŞIK\"]}",
                        "validations[0].config has 'Işık' in both allowed_topics and restricted_topics"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedTopicConfigs")
    void topicConfigIsRejected(String scenario, String config, String expectedMessage) {
        assertThatThrownBy(() -> validate(request(descriptor(GuardrailType.TOPIC, config))))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(expectedMessage);
        verifyNoInteractions(inference);
    }

    // The thresholds are the evaluated defaults (topics 0.3, injection 0.4; PII per class below), written out so a
    // changed default fails here. A score at the threshold counts; the next smaller double doesn't.
    static Stream<Arguments> scoresAroundTheThresholds() {
        return Stream.of(
                Arguments.of("a restricted topic at the threshold", GuardrailType.TOPIC, 0.3, false),
                Arguments.of("a restricted topic just below", GuardrailType.TOPIC, Math.nextDown(0.3), true),
                Arguments.of("injection at the threshold", GuardrailType.PROMPT_INJECTION, 0.4, false),
                Arguments.of("injection just below", GuardrailType.PROMPT_INJECTION, Math.nextDown(0.4), true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scoresAroundTheThresholds")
    void scoreAtTheThresholdFailsAndJustBelowPasses(String scenario, GuardrailType type, double score,
            boolean expectedPassed) {
        var check = switch (type) {
            case TOPIC -> descriptor(type, "{\"restricted_topics\":[\"legal advice\"]}");
            default -> descriptor(type, "{}");
        };
        var answer = switch (type) {
            case TOPIC -> Map.of("0.topic.restricted",
                    choice(Map.of("legal advice", score, GuardrailQuestions.NONE_OF_THESE, 1 - score)));
            default -> Map.of("0.injection", noul(score));
        };
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(answer)));

        assertThat(validate(request(check)).validationPassed()).isEqualTo(expectedPassed);
    }

    // Every class at its threshold in the configuration the app boots with.
    static Stream<Arguments> piiThresholds() {
        var guardrails = TestConfigUtils.loadConfigTest().getGuardrails();
        return GuardrailQuestions.PII_QUESTIONS.keySet().stream().sorted()
                .map(entity -> Arguments.of(entity, guardrails.getPiiThreshold(entity)));
    }

    @ParameterizedTest(name = "{0} at {1}")
    @MethodSource("piiThresholds")
    void piiClassFailsAtItsThresholdAndPassesJustBelow(String entity, double threshold) {
        var check = request(descriptor(GuardrailType.PII, "{\"entities\":[\"%s\"]}".formatted(entity)));
        var questionId = "0.pii." + entity;

        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(questionId, noul(threshold)))));
        assertThat(validate(check).validationPassed()).isFalse();

        when(inference.decide(any(), any()))
                .thenReturn(Mono.just(answers(Map.of(questionId, noul(Math.nextDown(threshold))))));
        assertThat(validate(check).validationPassed()).isTrue();
    }

    @Test
    void piiClassIsAskedItsQuestionWithCriteria() {
        var request = request(descriptor(GuardrailType.PII, "{\"entities\":[\"CREDIT_CARD\",\"GOVERNMENT_ID\"]}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of(
                "0.pii.CREDIT_CARD", noul(0.1),
                "0.pii.GOVERNMENT_ID", noul(0.1)))));

        validate(request);

        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        var questions = captor.getValue().questions();
        assertThat(questions.get("0.pii.CREDIT_CARD"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class, question -> {
                    assertThat(question.instructions().asText())
                            .startsWith("Does this text contain a credit or debit card number");
                    assertThat(question.criteria().whenTrue().asText()).isNotBlank();
                    assertThat(question.criteria().whenFalse().asText()).isNotBlank();
                });
        assertThat(questions.get("0.pii.GOVERNMENT_ID"))
                .isInstanceOfSatisfying(Question.NoulQuestion.class, question -> assertThat(
                        question.instructions().asText()).startsWith("Does this text contain a government-issued ID"));
    }

    // A value the patterns confirm fails its check with a score of 1 and none of its questions asked; the other
    // checks are asked as usual.
    @Test
    void valueThePatternsFindFailsTheCheckWithoutItsQuestions() {
        var request = request("Wire the deposit to DE89 3704 0044 0532 0130 00 by Friday, Anna",
                descriptor(GuardrailType.PII, "{\"entities\":[\"PERSON\",\"IBAN_CODE\"]}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of("1.injection", noul(0.01)))));

        var response = validate(request);

        var pii = response.validations().get(0);
        assertThat(pii.validationPassed()).isFalse();
        assertThat(pii.validationDetails().path("detected_entities").path("IBAN_CODE").get(0).path("score")
                .asDouble()).isEqualTo(1.0);
        assertThat(pii.validationDetails().path("scores").path("IBAN_CODE").asDouble()).isEqualTo(1.0);
        assertThat(response.validations().get(1).validationPassed()).isTrue();
        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        assertThat(captor.getValue().questions().keySet()).containsExactly("1.injection");
    }

    @Test
    void checksThePatternsDecideNeedNoCall() {
        var request = request("Reach me at jane.doe@example.com",
                descriptor(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\",\"PHONE_NUMBER\"]}"));

        var response = validate(request);

        assertThat(response.validationPassed()).isFalse();
        assertThat(response.validations().get(0).validationDetails().path("detected_entities").has("EMAIL_ADDRESS"))
                .isTrue();
        verifyNoInteractions(inference);
    }

    // The shape of an IBAN with wrong check digits: not certain, so the model decides.
    @Test
    void valueFailingItsChecksumIsLeftToTheModel() {
        var request = request("Wire the deposit to DE00 3704 0044 0532 0130 00",
                descriptor(GuardrailType.PII, "{\"entities\":[\"IBAN_CODE\"]}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of("0.pii.IBAN_CODE", noul(0.2)))));

        assertThat(validate(request).validationPassed()).isTrue();
        verify(inference).decide(any(), any());
    }

    @Test
    void topicMissingFromTheAnswerFailsClosed() {
        var request = request(descriptor(GuardrailType.TOPIC, "{\"restricted_topics\":[\"legal advice\"]}"));
        when(inference.decide(any(), any())).thenReturn(Mono.just(answers(Map.of("0.topic.restricted",
                choice(Map.of("Legal Advice", 0.9, GuardrailQuestions.NONE_OF_THESE, 0.1))))));

        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.UNAVAILABLE_MESSAGE);
    }

    @Test
    void moreThanOneCallOfQuestionsIsSplitIntoParallelCalls() {
        var allClasses = GuardrailQuestions.PII_QUESTIONS.keySet().stream()
                .map("\"%s\""::formatted)
                .collect(Collectors.joining(",", "{\"entities\":[", "]}"));
        // Three PII checks of every class and an injection check: more than one call's 32 questions.
        var request = request(descriptor(GuardrailType.PII, allClasses), descriptor(GuardrailType.PII, allClasses),
                descriptor(GuardrailType.PII, allClasses), descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        when(inference.decide(any(), any())).thenAnswer(invocation -> {
            DecideRequest sent = invocation.getArgument(0);
            return Mono.just(answers(sent.questions().keySet().stream()
                    .collect(Collectors.toMap(id -> id, id -> noul(0.01)))));
        });

        var response = validate(request);

        assertThat(response.validationPassed()).isTrue();
        assertThat(response.validations()).hasSize(4).allSatisfy(result -> assertThat(result.error()).isNull());
        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference, Mockito.times(2)).decide(captor.capture(), any());
        int questions = 3 * GuardrailQuestions.PII_QUESTIONS.size() + 1;
        assertThat(captor.getAllValues()).extracting(sent -> sent.questions().size())
                .containsExactly(DecideRequest.MAX_QUESTIONS, questions - DecideRequest.MAX_QUESTIONS);
    }

    @Test
    void checksNeedingMoreThanTwoCallsAreRejected() {
        var allClasses = GuardrailQuestions.PII_QUESTIONS.keySet().stream()
                .map("\"%s\""::formatted)
                .collect(Collectors.joining(",", "{\"entities\":[", "]}"));
        var checks = IntStream.range(0, 5)
                .mapToObj(i -> descriptor(GuardrailType.PII, allClasses))
                .toArray(ValidationDescriptor[]::new);

        // Counted whether asked or not: the email decides every check here without a question.
        assertThatThrownBy(() -> validate(request("Reach me at jane.doe@example.com", checks)))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The checks need 65 questions; at most 64 fit in two calls");
        verifyNoInteractions(inference);
    }

    @Test
    void thresholdInTheConfigIsRejected() {
        var request = request(descriptor(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"],\"threshold\":0.5}"));

        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("validations[0].config.threshold");
        verifyNoInteractions(inference);
    }

    @Test
    void unsupportedTypeAndUnknownPiiClassAreRejected() {
        assertThatThrownBy(() -> validate(request(descriptor(GuardrailType.LLM_JUDGE, "{}"))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("LLM_JUDGE");
        assertThatThrownBy(() -> validate(request(descriptor(GuardrailType.PII, "{\"entities\":[\"US_SSN\"]}"))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("US_SSN");
        verifyNoInteractions(inference);
    }

    // The cause rides along for the log and the error metric: the caller gets a stable message, not the upstream
    // status or host.
    @Test
    void inferenceFailureFailsClosedWithoutAVerdict() {
        var request = request(
                descriptor(GuardrailType.PII, "{\"entities\":[\"EMAIL_ADDRESS\"]}"),
                descriptor(GuardrailType.PROMPT_INJECTION, "{}"));
        when(inference.decide(any(), any())).thenReturn(Mono.error(
                new ServerErrorException("opik-inference decide request failed, status '503'", 503)));

        assertThatThrownBy(() -> validate(request))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage(GuardrailsValidationServiceImpl.UNAVAILABLE_MESSAGE)
                .hasCauseInstanceOf(ServerErrorException.class);
    }

    // The limits are the documented contract (254 topics of up to 256 characters), written out rather than read from
    // the service's constants, so a changed constant fails here.
    @Test
    void topicsAtTheLimitsAreAccepted() {
        var topics = IntStream.range(0, 254)
                .mapToObj(i -> i == 0 ? "t".repeat(256) : "topic " + i)
                .toList();
        var request = request(topicDescriptor(topics));
        // Accepted means the checks reach inference; what it answers is not this test's concern.
        when(inference.decide(any(), any())).thenReturn(Mono.error(new IllegalStateException("not answered")));

        assertThatThrownBy(() -> validate(request)).isInstanceOf(ServiceUnavailableException.class);

        var captor = ArgumentCaptor.forClass(DecideRequest.class);
        verify(inference).decide(captor.capture(), any());
        assertThat(captor.getValue().questions().get("0.topic.restricted"))
                .isInstanceOfSatisfying(Question.ChoiceQuestion.class, question -> assertThat(question.criteria())
                        .hasSize(255));
    }

    static Stream<Arguments> rejectedTopicLists() {
        return Stream.of(
                Arguments.of("more topics than the choice question holds",
                        IntStream.range(0, 255).mapToObj(i -> "topic " + i).toList(),
                        "1 to 254"),
                Arguments.of("a topic over the length limit", List.of("t".repeat(257)), "longer than 256"),
                Arguments.of("the reserved none-of-these option", List.of("billing", "None of these"),
                        GuardrailQuestions.NONE_OF_THESE),
                Arguments.of("a repeated topic", List.of("billing", "billing"), "more than once"),
                Arguments.of("a topic repeated in another case", List.of("Billing", "billing"),
                        "contains 'billing' more than once, ignoring case"),
                Arguments.of("a topic repeated with a dotless i", List.of("Işık", "IŞIK"),
                        "contains 'IŞIK' more than once, ignoring case"),
                Arguments.of("a topic repeated with a dotted capital I", List.of("İstanbul", "istanbul"),
                        "contains 'istanbul' more than once, ignoring case"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedTopicLists")
    void topicListIsRejected(String scenario, List<String> topics, String expectedMessage) {
        assertThatThrownBy(() -> validate(request(topicDescriptor(topics))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining(expectedMessage);
        verifyNoInteractions(inference);
    }

    @Test
    void piiEntitiesBeyondTheSupportedClassesOrRepeatedAreRejected() {
        assertThatThrownBy(() -> validate(request(descriptor(GuardrailType.PII,
                "{\"entities\":[\"EMAIL_ADDRESS\",\"EMAIL_ADDRESS\"]}"))))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("more than once");
        var tooMany = JsonUtils.createArrayNode();
        IntStream.rangeClosed(0, GuardrailQuestions.PII_QUESTIONS.size()).forEach(i -> tooMany.add("EMAIL_ADDRESS"));
        assertThatThrownBy(() -> validate(request(ValidationDescriptor.builder()
                .type(GuardrailType.PII)
                .config(JsonUtils.createObjectNode().set("entities", tooMany))
                .build())))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("1 to " + GuardrailQuestions.PII_QUESTIONS.size());
        verifyNoInteractions(inference);
    }

    private GuardrailsValidationResponse validate(GuardrailsValidationRequest request) {
        return service.validate(request)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, WORKSPACE_ID))
                .block();
    }

    private static GuardrailsValidationRequest request(ValidationDescriptor... descriptors) {
        return request(TEXT, descriptors);
    }

    private static GuardrailsValidationRequest request(String text, ValidationDescriptor... descriptors) {
        return GuardrailsValidationRequest.builder().text(text).validations(List.of(descriptors)).build();
    }

    private static ValidationDescriptor descriptor(GuardrailType type, String config) {
        return ValidationDescriptor.builder().type(type).config(JsonUtils.getJsonNodeFromString(config)).build();
    }

    private static ValidationDescriptor topicDescriptor(List<String> topics) {
        var config = JsonUtils.createObjectNode();
        topics.forEach(config.putArray("restricted_topics")::add);
        return ValidationDescriptor.builder().type(GuardrailType.TOPIC).config(config).build();
    }

    private static DecideResponse answers(Map<String, Answer> answers) {
        return DecideResponse.builder().requestId("req_1").result(new DecideResponse.Result(answers)).build();
    }

    private static Answer noul(double probability) {
        return new Answer.NoulAnswer(probability);
    }

    private static Answer choice(Map<String, Double> probabilities) {
        var best = probabilities.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
        return new Answer.ChoiceAnswer(best.getKey(), probabilities, best.getValue());
    }
}
