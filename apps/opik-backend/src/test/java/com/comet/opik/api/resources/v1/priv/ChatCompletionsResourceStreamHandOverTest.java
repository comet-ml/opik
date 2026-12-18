package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.ChunkedOutputHandlers;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A provider can write to the stream, or close it, from its own thread while the request thread hands the response
 * to Jersey. That overlap can't be forced through HTTP, so this test starts the provider call inside the hand-over.
 */
class ChatCompletionsResourceStreamHandOverTest {

    /** Long enough for a provider call that is not held back to finish, which is what the test must catch. */
    private static final Duration PROVIDER_CALL_HELD_BACK = Duration.ofMillis(200);

    static Stream<Named<Consumer<ChunkedOutputHandlers>>> providerCallWaitsForTheHandOver() {
        return Stream.of(
                Named.of("message", handlers -> handlers.handleMessage(new ErrorMessage("message"))),
                Named.of("error",
                        handlers -> handlers.handleError(new ErrorMessage(HttpStatus.SC_BAD_REQUEST, "error"))),
                Named.of("close", ChunkedOutputHandlers::handleClose));
    }

    @ParameterizedTest
    @MethodSource
    void providerCallWaitsForTheHandOver(Consumer<ChunkedOutputHandlers> providerCall) throws Exception {
        var workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
        var request = ChatCompletionRequest.builder()
                .model(RandomStringUtils.secure().nextAlphanumeric(32))
                .stream(true)
                .addUserMessage(RandomStringUtils.secure().nextAlphanumeric(32))
                .build();
        var chatCompletionService = mock(ChatCompletionService.class);
        var llmProviderFactory = mock(LlmProviderFactory.class);
        var asyncResponse = mock(AsyncResponse.class);
        var handlers = new AtomicReference<ChunkedOutputHandlers>();
        var providerCallFuture = new AtomicReference<Future<?>>();
        when(llmProviderFactory.getResolvedModelInfo(request.model())).thenReturn(
                new LlmProviderFactory.ResolvedModelInfo(request.model(),
                        RandomStringUtils.secure().nextAlphanumeric(32)));
        doAnswer(invocation -> {
            handlers.set(invocation.getArgument(2));
            return null;
        }).when(chatCompletionService).createAndStreamResponse(eq(request), eq(workspaceId),
                any(ChunkedOutputHandlers.class));
        var resource = new ChatCompletionsResource(
                () -> RequestContext.builder().workspaceId(workspaceId).build(), chatCompletionService,
                llmProviderFactory);

        try (var providerExecutor = Executors.newSingleThreadExecutor()) {
            when(asyncResponse.resume(any(Response.class))).thenAnswer(invocation -> {
                var result = providerExecutor.submit(() -> providerCall.accept(handlers.get()));
                providerCallFuture.set(result);
                assertThatThrownBy(() -> result.get(PROVIDER_CALL_HELD_BACK.toMillis(), TimeUnit.MILLISECONDS))
                        .isExactlyInstanceOf(TimeoutException.class);
                return true;
            });

            resource.create(request, asyncResponse);

            assertThat(providerCallFuture.get()).isNotNull();
            providerCallFuture.get().get(5, TimeUnit.SECONDS);
        }
    }
}
