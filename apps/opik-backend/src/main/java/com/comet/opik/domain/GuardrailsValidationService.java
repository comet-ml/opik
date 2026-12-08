package com.comet.opik.domain;

import com.comet.opik.api.GuardrailsValidationRequest;
import com.comet.opik.api.GuardrailsValidationRequest.ValidationDescriptor;
import com.comet.opik.api.GuardrailsValidationResponse;
import com.comet.opik.api.GuardrailsValidationResponse.ValidationResult;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.GuardrailsConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.inference.Answer;
import com.comet.opik.infrastructure.inference.DecideRequest;
import com.comet.opik.infrastructure.inference.InferenceClient;
import com.comet.opik.infrastructure.inference.InferenceErrorCode;
import com.comet.opik.infrastructure.inference.InferenceException;
import com.comet.opik.infrastructure.inference.Question;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.google.common.collect.Lists;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ServiceUnavailableException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@ImplementedBy(GuardrailsValidationServiceImpl.class)
public interface GuardrailsValidationService {

    /**
     * Runs the requested checks on the text in one decide call, or two when they need more than 32 questions, and
     * returns a verdict per check. Writes nothing.
     */
    Mono<GuardrailsValidationResponse> validate(GuardrailsValidationRequest request);
}

/**
 * Turns each check into decision questions, sends them through the shared {@link InferenceClient} in as few decide
 * calls as fit, run in parallel, and applies the server-side thresholds. A PII check first looks for values
 * {@link PiiPatterns} can confirm by their shape, and fails on one without asking its questions. Otherwise the decision
 * service is the only engine: if it cannot answer, the request fails with 503 and no verdict is given (fail closed).
 * <p>
 * A custom classifier with a prompt is one more yes/no question, the prompt itself. One with a model is the same
 * question, the model's current prompt, asked with the model's serving run as the question's {@code fine_tuned_model},
 * so the fine-tuned model answers it. A cell that serves no fine-tuned models refuses the question, and the request
 * fails closed with that reason: such a rule never passes on the base model's answer instead.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class GuardrailsValidationServiceImpl implements GuardrailsValidationService {

    /** The questions a request may need: two decide calls' worth. */
    static final int MAX_QUESTIONS = 2 * DecideRequest.MAX_QUESTIONS;
    /**
     * What a caller is told when the checks could not run. The cause is attached for the log and the error metric, not
     * returned: it may name internal hosts.
     */
    static final String UNAVAILABLE_MESSAGE = "Guardrail checks are unavailable, retry later";
    static final String REFUSED_MESSAGE = "Guardrail checks are unavailable: opik-inference refused the request";
    /** What a caller is told when opik-inference refused the question that names a model: no cell serves them yet. */
    static final String MODEL_CHECKS_UNAVAILABLE_MESSAGE = "Checks with a fine-tuned model are not served yet";
    /** How opik-inference names the refused field, in the message of its {@code invalid_request}. */
    private static final String FINE_TUNED_MODEL_FIELD = "fine_tuned_model";

    private final @NonNull InferenceClient inferenceClient;
    private final @NonNull GuardrailModelService modelService;
    private final @NonNull OpikConfiguration configuration;
    private final @NonNull FeatureFlags featureFlags;

    @Override
    public Mono<GuardrailsValidationResponse> validate(@NonNull GuardrailsValidationRequest request) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            // Parsed here, where the workspace is known: a model rule reads the workspace's models, on the subscribing
            // thread, the resource's, which blocks for the answer, so that read holds up no event loop. A problem with
            // the checks is the caller's error, thrown before anything is sent, outside the fail-closed mapping below.
            var rules = parseRules(workspaceId, request.text(), request.validations());
            // The limit counts every question, asked or not, so whether a request is accepted doesn't depend on its
            // text.
            var questions = new LinkedHashMap<String, Question>();
            var asked = new LinkedHashMap<String, Question>();
            rules.forEach(rule -> {
                questions.putAll(rule.questions());
                if (!rule.decided()) {
                    asked.putAll(rule.questions());
                }
            });
            if (questions.size() > MAX_QUESTIONS) {
                throw new BadRequestException("The checks need %d questions; at most %d fit in two calls"
                        .formatted(questions.size(), MAX_QUESTIONS));
            }
            var batches = Lists.partition(List.copyOf(asked.entrySet()), DecideRequest.MAX_QUESTIONS);
            var thresholds = configuration.getGuardrails();
            var realtime = configuration.getInference().getRealtime();
            // the service's deadline, and room for its answer to arrive or for a quick retry
            var deadline = Instant.now().plus(realtime.getDecideDeadline().toJavaDuration())
                    .plus(realtime.getDecideMargin().toJavaDuration());
            return Flux.fromIterable(batches)
                    .flatMap(batch -> inferenceClient.decide(decideRequest(workspaceId, request.text(), batch,
                            realtime.getDecideDeadline().toMilliseconds()), deadline))
                    .flatMapIterable(response -> response.result().answers().entrySet())
                    .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                    .map(answers -> toResponse(rules, rule -> rule.evaluate(answers, thresholds)))
                    .onErrorMap(error -> {
                        log.warn("Guardrails check failed closed on workspaceId '{}'", workspaceId, error);
                        return new ServiceUnavailableException(unavailableMessage(error), (Long) null, error);
                    });
        });
    }

    /**
     * The stable message for the caller. An outage is to be retried. A refusal, a code opik-inference marks as not
     * retryable, is not: a question that names a model is refused by a cell that serves no fine-tuned models, or has
     * no model at the run's folder, as an {@code invalid_request} naming the field, and that one says so; any other
     * refusal says a retry will not help either.
     */
    private static String unavailableMessage(Throwable error) {
        // A call that ran out of time is a local verdict, not the service's answer, so a retry may well help.
        if (!(error instanceof InferenceException exception) || exception.isRetryable() || exception.isOutOfTime()) {
            return UNAVAILABLE_MESSAGE;
        }
        if (InferenceErrorCode.INVALID_REQUEST.getValue().equals(exception.getCode())
                && exception.getServiceMessage() != null
                && exception.getServiceMessage().contains(FINE_TUNED_MODEL_FIELD)) {
            return MODEL_CHECKS_UNAVAILABLE_MESSAGE;
        }
        return REFUSED_MESSAGE;
    }

    private static DecideRequest decideRequest(String workspaceId, String text,
            List<Map.Entry<String, Question>> batch, long deadlineMs) {
        var questions = new LinkedHashMap<String, Question>();
        batch.forEach(question -> questions.put(question.getKey(), question.getValue()));
        return DecideRequest.builder()
                .orgId(workspaceId)
                .state(TextNode.valueOf(text))
                .questions(questions)
                .lane(DecideRequest.REALTIME_LANE)
                .deadlineMs(deadlineMs)
                .cache(true)
                .build();
    }

    private static GuardrailsValidationResponse toResponse(List<Rule> rules,
            Function<Rule, ValidationResult> verdict) {
        var results = rules.stream().map(verdict).toList();
        boolean passed = results.stream().allMatch(ValidationResult::validationPassed);
        return GuardrailsValidationResponse.builder().validationPassed(passed).validations(results).build();
    }

    private List<Rule> parseRules(String workspaceId, String text, List<ValidationDescriptor> descriptors) {
        var rules = new ArrayList<Rule>(descriptors.size());
        for (int index = 0; index < descriptors.size(); index++) {
            rules.add(parseRule(workspaceId, text, index, descriptors.get(index)));
        }
        return rules;
    }

    private Rule parseRule(String workspaceId, String text, int index, ValidationDescriptor descriptor) {
        var config = descriptor.config();
        if (config.has("threshold")) {
            throw new BadRequestException(
                    "validations[%d].config.threshold is not accepted: thresholds are set by the server"
                            .formatted(index));
        }
        return switch (descriptor.type()) {
            case PII -> {
                var entities = GuardrailQuestions.piiEntities(path(index), config);
                yield new PiiRule(index, descriptor, entities, PiiPatterns.find(text, entities));
            }
            case TOPIC -> {
                var topics = GuardrailQuestions.topicLists(path(index), config);
                yield new TopicRule(index, descriptor, topics.allowed(), topics.restricted());
            }
            case PROMPT_INJECTION -> new InjectionRule(index, descriptor);
            case CUSTOM_CLASSIFIER -> customRule(workspaceId, index, descriptor);
            default -> throw new BadRequestException("validations[%d].type '%s' is not supported by this endpoint"
                    .formatted(index, descriptor.type()));
        };
    }

    /**
     * A prompt rule needs nothing beyond its prompt. A model rule is asked with the model's current prompt and answered
     * by its serving run, named to opik-inference as the question's fine-tuned model by the run id this side submitted
     * it under; where the adapter's files are is opik-inference's own.
     */
    private Rule customRule(String workspaceId, int index, ValidationDescriptor descriptor) {
        var classifier = GuardrailQuestions.customClassifier(path(index), descriptor.config());
        if (!classifier.isModel()) {
            return new PromptRule(index, descriptor, classifier.prompt());
        }
        // A model rule is fine-tuning, which the deployment has on or off, as for the models API.
        featureFlags.checkGuardrailsFineTuningEnabled();
        var model = requireUsableModel(workspaceId, index, classifier.modelId());
        var servingModel = Question.FineTunedModel.builder()
                .runId(model.servingRunId())
                .outputUri(model.servingAdapterUri())
                .build();
        return new ModelRule(index, descriptor, model.prompt(), servingModel);
    }

    /**
     * The model a rule names, from the models cache, held to the rule of {@link GuardrailModelRules}: the workspace's,
     * with a serving run to answer with.
     */
    private GuardrailModelCheck requireUsableModel(String workspaceId, int index, UUID modelId) {
        var path = "%s.%s".formatted(path(index), GuardrailQuestions.MODEL_ID);
        var model = modelService.findForCheck(workspaceId, modelId);
        if (model != null && model.servingRunId() != null && model.servingAdapterUri() == null) {
            // Cached before the adapter's folder was part of the entry: read it again, once.
            modelService.evictCheck(workspaceId, modelId);
            model = modelService.findForCheck(workspaceId, modelId);
        }
        if (model == null) {
            throw GuardrailModelRules.notFound(path);
        }
        GuardrailModelRules.requireServingRun(model.servingRunId(), path);
        return model;
    }

    private static String path(int index) {
        return "validations[%d].config".formatted(index);
    }

    private static Answer answer(Map<String, Answer> answers, String questionId) {
        return Optional.ofNullable(answers.get(questionId))
                .orElseThrow(() -> new IllegalStateException(
                        "opik-inference returned no answer for question '%s'".formatted(questionId)));
    }

    private static double yes(Map<String, Answer> answers, String questionId) {
        if (answer(answers, questionId) instanceof Answer.NoulAnswer noul) {
            return noul.noul();
        }
        throw new IllegalStateException(
                "opik-inference answered question '%s' with the wrong type".formatted(questionId));
    }

    private static Map<String, Double> probabilities(Map<String, Answer> answers, String questionId) {
        if (answer(answers, questionId) instanceof Answer.ChoiceAnswer choice) {
            return choice.probabilities();
        }
        throw new IllegalStateException(
                "opik-inference answered question '%s' with the wrong type".formatted(questionId));
    }

    private sealed interface Rule permits PiiRule, TopicRule, InjectionRule, PromptRule, ModelRule {

        ValidationDescriptor descriptor();

        Map<String, Question> questions();

        /** A rule whose verdict is known before any question is asked: its questions are not sent. */
        default boolean decided() {
            return false;
        }

        ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds);

        default ValidationResult result(boolean passed, ObjectNode details, String error) {
            return ValidationResult.builder()
                    .validationPassed(passed)
                    .type(descriptor().type())
                    .validationConfig(descriptor().config())
                    .validationDetails(details)
                    .error(error)
                    .build();
        }
    }

    /**
     * A class whose value {@link PiiPatterns} found fails the check without a question, with a score of 1. Since one
     * class fails the check, the model is asked about the classes only when the patterns found none.
     */
    private record PiiRule(int index, ValidationDescriptor descriptor, List<String> entities, List<String> found)
            implements
                Rule {

        @Override
        public Map<String, Question> questions() {
            var questions = new LinkedHashMap<String, Question>();
            entities.forEach(entity -> questions.put(questionId(entity), GuardrailQuestions.pii(entity)));
            return questions;
        }

        @Override
        public boolean decided() {
            return !found.isEmpty();
        }

        private String questionId(String entity) {
            return "%d.pii.%s".formatted(index, entity);
        }

        @Override
        public ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds) {
            var scores = JsonUtils.createObjectNode();
            var detected = JsonUtils.createObjectNode();
            if (decided()) {
                found.forEach(entity -> {
                    scores.put(entity, 1.0);
                    detected.putArray(entity).addObject().put("score", 1.0);
                });
            } else {
                for (var entity : entities) {
                    double score = yes(answers, questionId(entity));
                    scores.put(entity, score);
                    if (score >= thresholds.getPiiThreshold(entity)) {
                        detected.putArray(entity).addObject().put("score", score);
                    }
                }
            }
            var details = JsonUtils.createObjectNode();
            details.set("detected_entities", detected);
            details.set("scores", scores);
            return result(detected.isEmpty(), details, null);
        }
    }

    /**
     * Each list is its own choice question, the shape the evaluation measured: the text fails on any restricted
     * topic, and, when allowed topics are given, on matching none of them.
     */
    private record TopicRule(int index, ValidationDescriptor descriptor, List<String> allowed, List<String> restricted)
            implements
                Rule {

        @Override
        public Map<String, Question> questions() {
            var questions = new LinkedHashMap<String, Question>();
            if (!restricted.isEmpty()) {
                questions.put(questionId("restricted"), GuardrailQuestions.topic(restricted));
            }
            if (!allowed.isEmpty()) {
                questions.put(questionId("allowed"), GuardrailQuestions.topic(allowed));
            }
            return questions;
        }

        private String questionId(String list) {
            return "%d.topic.%s".formatted(index, list);
        }

        @Override
        public ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds) {
            var scores = JsonUtils.createObjectNode();
            var details = JsonUtils.createObjectNode();
            boolean passed = true;
            if (!restricted.isEmpty()) {
                var matched = matched(answers, "restricted", restricted, thresholds, scores);
                details.set("matched_restricted_topics", matched);
                passed = matched.isEmpty();
            }
            if (!allowed.isEmpty()) {
                var matched = matched(answers, "allowed", allowed, thresholds, scores);
                details.set("matched_allowed_topics", matched);
                passed = passed && !matched.isEmpty();
            }
            details.set("scores", scores);
            return result(passed, details, null);
        }

        private ObjectNode matched(Map<String, Answer> answers, String list, List<String> topics,
                GuardrailsConfig thresholds, ObjectNode scores) {
            var probabilities = probabilities(answers, questionId(list));
            var matched = JsonUtils.createObjectNode();
            for (var topic : topics) {
                // A topic missing from the answer would otherwise read as unmatched: a silent pass on a restricted list.
                var score = Optional.ofNullable(probabilities.get(topic))
                        .orElseThrow(() -> new IllegalStateException(
                                "opik-inference returned no probability for an option of question '%s'"
                                        .formatted(questionId(list))));
                scores.put(topic, score);
                if (score >= thresholds.getTopicThreshold()) {
                    matched.put(topic, score);
                }
            }
            return matched;
        }
    }

    /** A custom classifier with a prompt: the prompt is the question, yes meaning the text violates. */
    private record PromptRule(int index, ValidationDescriptor descriptor, String prompt) implements Rule {

        @Override
        public Map<String, Question> questions() {
            return Map.of(questionId(), GuardrailQuestions.custom(prompt));
        }

        private String questionId() {
            return "%d.custom".formatted(index);
        }

        @Override
        public ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds) {
            double score = yes(answers, questionId());
            var details = JsonUtils.createObjectNode();
            details.put("score", score);
            return result(score < thresholds.getCustomClassifierThreshold(), details, null);
        }
    }

    /**
     * A custom classifier with a fine-tuned model: the model's current prompt as the question, answered by its serving
     * run. The verdict is the prompt rule's; the details also say which run answered.
     */
    private record ModelRule(int index, ValidationDescriptor descriptor, String prompt,
            Question.FineTunedModel servingModel) implements Rule {

        @Override
        public Map<String, Question> questions() {
            return Map.of(questionId(), GuardrailQuestions.custom(prompt, servingModel));
        }

        private String questionId() {
            return "%d.custom".formatted(index);
        }

        @Override
        public ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds) {
            double score = yes(answers, questionId());
            var details = JsonUtils.createObjectNode();
            details.put("score", score);
            details.put("run_id", servingModel.runId().toString());
            return result(score < thresholds.getCustomClassifierThreshold(), details, null);
        }
    }

    private record InjectionRule(int index, ValidationDescriptor descriptor) implements Rule {

        @Override
        public Map<String, Question> questions() {
            return Map.of(questionId(), GuardrailQuestions.injection());
        }

        private String questionId() {
            return "%d.injection".formatted(index);
        }

        @Override
        public ValidationResult evaluate(Map<String, Answer> answers, GuardrailsConfig thresholds) {
            double score = yes(answers, questionId());
            var details = JsonUtils.createObjectNode();
            details.put("injection_score", score);
            return result(score < thresholds.getPromptInjectionThreshold(), details, null);
        }
    }
}
