package com.comet.opik.infrastructure.llm.openai;

import com.comet.opik.api.LlmProvider;
import com.comet.opik.domain.llm.ProviderErrorMessageValidator;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.decisions.DecisionsClient;
import com.comet.opik.infrastructure.llm.decisions.DecisionsQuestion;
import com.comet.opik.infrastructure.llm.decisions.DecisionsRequest;
import com.comet.opik.infrastructure.llm.decisions.DecisionsResponse;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.decisions.Decision;
import com.openai.models.decisions.DecisionChoiceOption;
import com.openai.models.decisions.DecisionChoiceValue;
import com.openai.models.decisions.DecisionCreateParams;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;

/**
 * Client for OpenAI's Decisions API ({@code POST {base URL}/decisions}), which serves gpt-6-luna to rules that ask
 * for it. Calls go through the official SDK client of the Responses API path, so they reach the workspace's OpenAI
 * base URL over the same guarded transport and with the same SDK retries.
 *
 * <p>It takes and returns the types of the OpenRouter Decisions client, so the scoring service treats both alike:
 * each yes/no question is asked as a {@code predicate} named by its key, and its answer comes back with the
 * probability of yes in {@code noul}; each {@code choice} question is asked with its criteria as the choices, and its
 * answer comes back with the picked choice and each choice's probability. A refusal has no answer and is left out, so
 * its score is unreadable.
 *
 * <p>Errors carry the upstream status, as with the OpenRouter client: 4xx as {@link ClientErrorException} and 5xx as
 * {@link ServerErrorException}, so the online-scoring consumer drops permanent failures and redelivers transient ones.
 * The base URL is the workspace's, so the upstream message passes the same {@link ProviderErrorMessageValidator} as
 * the chat path: it is kept only when it names an error OpenAI documents and reads as short plain text.
 */
@RequiredArgsConstructor
public class OpenAiDecisionsClient implements DecisionsClient {

    static final String PREDICATE_TYPE = "predicate";

    private final @NonNull OpenAIClientGenerator clientGenerator;
    private final @NonNull ProviderErrorMessageValidator errorMessageValidator;

    @Override
    public LlmProvider provider() {
        return LlmProvider.OPEN_AI;
    }

    @Override
    public Mono<DecisionsResponse> decide(@NonNull DecisionsRequest request,
            @NonNull LlmProviderClientApiConfig config) {
        return Mono.fromCallable(() -> clientGenerator.newResponsesApiClient(config, request.model(), null, false, null)
                .decisions()
                .create(toParams(request)))
                .subscribeOn(Schedulers.boundedElastic())
                .map(OpenAiDecisionsClient::toResponse)
                .onErrorMap(OpenAIServiceException.class, this::toWebApplicationException);
    }

    private static DecisionCreateParams toParams(DecisionsRequest request) {
        var params = DecisionCreateParams.builder()
                .model(request.model())
                .input(request.state());
        request.questions().forEach((name, question) -> {
            if (DecisionsQuestion.CHOICE_TYPE.equals(question.type())) {
                var choice = DecisionCreateParams.Question.Choice.builder()
                        .name(name)
                        .instructions(question.instructions());
                question.criteria().forEach((value, description) -> choice.addChoice(
                        DecisionChoiceOption.builder().value(value).description(description).build()));
                params.addQuestion(choice.build());
            } else {
                params.addQuestion(DecisionCreateParams.Question.Predicate.builder()
                        .name(name)
                        .instructions(question.instructions())
                        .build());
            }
        });
        return params.build();
    }

    private static DecisionsResponse toResponse(Decision decision) {
        var answers = new LinkedHashMap<String, DecisionsResponse.Answer>();
        for (var answer : decision.answers()) {
            if (answer.isPredicate()) {
                var predicate = answer.asPredicate();
                predicate.name().ifPresent(name -> answers.put(name, DecisionsResponse.Answer.builder()
                        .type(PREDICATE_TYPE)
                        .noul(predicate.probability())
                        .build()));
            } else if (answer.isChoice()) {
                var choice = answer.asChoice();
                var probabilities = new LinkedHashMap<String, Double>();
                choice.probabilities().forEach(option -> probabilities.put(valueOf(option.value()),
                        option.probability()));
                choice.name().ifPresent(name -> answers.put(name, DecisionsResponse.Answer.builder()
                        .type(DecisionsQuestion.CHOICE_TYPE)
                        .choice(valueOf(choice.choice()))
                        .probabilities(probabilities)
                        .build()));
            }
        }
        var usage = decision.usage();
        return DecisionsResponse.builder()
                .model(decision.model())
                .answers(answers)
                .usage(DecisionsResponse.Usage.builder()
                        .inputTokens(Math.toIntExact(usage.inputTokens()))
                        .outputTokens(Math.toIntExact(usage.outputTokens()))
                        .cachedInputTokens(Math.toIntExact(usage.inputTokensDetails().cachedTokens()))
                        .build())
                .build();
    }

    /** Choices are sent as strings, so a Boolean value comes back only from an unexpected answer. */
    private static String valueOf(DecisionChoiceValue value) {
        return value.string().orElseGet(() -> String.valueOf(value.asBool()));
    }

    private WebApplicationException toWebApplicationException(OpenAIServiceException exception) {
        int status = exception.statusCode();
        var upstreamMessage = errorMessageValidator.validate(LlmProviderOpenAiResponses.toErrorMessage(exception))
                .getMessage();
        var message = "OpenAI Decisions API request failed, status '%s', message '%s'"
                .formatted(status, upstreamMessage);
        return switch (Response.Status.Family.familyOf(status)) {
            case CLIENT_ERROR -> new ClientErrorException(message, status);
            // ServerErrorException rejects any non-5xx status with an IllegalArgumentException.
            case SERVER_ERROR -> new ServerErrorException(message, status);
            default -> new WebApplicationException(message, status);
        };
    }
}
