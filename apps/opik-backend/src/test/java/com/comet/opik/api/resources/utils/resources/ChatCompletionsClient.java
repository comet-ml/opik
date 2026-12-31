package com.comet.opik.api.resources.utils.resources;

import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.http.HttpStatus;
import org.glassfish.jersey.client.ChunkedInput;
import ru.vyarus.dropwizard.guice.test.ClientSupport;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class ChatCompletionsClient {

    private static final String RESOURCE_PATH = "%s/v1/private/chat/completions";

    private static final GenericType<ChunkedInput<String>> CHUNKED_INPUT_STRING_GENERIC_TYPE = new GenericType<>() {
    };

    private static final TypeReference<ChatCompletionResponse> CHAT_COMPLETION_RESPONSE_TYPE_REFERENCE = new TypeReference<>() {
    };

    private static final TypeReference<ErrorMessage> ERROR_MESSAGE_TYPE_REFERENCE = new TypeReference<>() {
    };

    private final ClientSupport clientSupport;
    private final String baseURI;

    public ChatCompletionsClient(ClientSupport clientSupport) {
        this.clientSupport = clientSupport;
        this.baseURI = TestUtils.getBaseUrl(clientSupport);
    }

    public ChatCompletionResponse create(String apiKey, String workspaceName, ChatCompletionRequest request) {
        assertThat(request.stream()).isFalse();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            return response.readEntity(ChatCompletionResponse.class);
        }
    }

    public ErrorMessage create(String apiKey, String workspaceName, ChatCompletionRequest request,
            int expectedStatusCode) {
        assertThat(request.stream()).isFalse();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatusCode);

            return response.readEntity(ErrorMessage.class);
        }
    }

    public ErrorMessage createWithSession(String sessionToken, String workspaceName, ChatCompletionRequest request,
            int expectedStatusCode) {
        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .cookie(RequestContext.SESSION_COOKIE, sessionToken)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatusCode);

            return response.readEntity(ErrorMessage.class);
        }
    }

    public List<ChatCompletionResponse> createAndStream(
            String apiKey, String workspaceName, ChatCompletionRequest request) {
        assertThat(request.stream()).isTrue();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.SERVER_SENT_EVENTS)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            return getStreamedEntities(response);
        }
    }

    public ErrorMessage createAndStreamError(
            String apiKey, String workspaceName, ChatCompletionRequest request, int expectedStatusCode) {
        assertThat(request.stream()).isTrue();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.SERVER_SENT_EVENTS)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatusCode);

            return response.readEntity(ErrorMessage.class);
        }
    }

    public List<ErrorMessage> createAndGetStreamedError(
            String apiKey, String workspaceName, ChatCompletionRequest request) {
        assertThat(request.stream()).isTrue();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.SERVER_SENT_EVENTS)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(request))) {

            return getStreamedError(response);
        }
    }

    /** Posts {@code body} as the frontend sends it, for fields such as {@code custom_parameters}. */
    public ErrorMessage create(String apiKey, String workspaceName, JsonNode body, int expectedStatusCode) {
        assertThat(body.path("stream").asBoolean()).isFalse();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(body))) {

            assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(expectedStatusCode);

            return response.readEntity(ErrorMessage.class);
        }
    }

    /** Posts {@code body} as the frontend sends it, for fields such as {@code custom_parameters}. */
    public List<ErrorMessage> createAndGetStreamedError(String apiKey, String workspaceName, JsonNode body) {
        assertThat(body.path("stream").asBoolean()).isTrue();

        try (var response = clientSupport.target(getCreateUrl())
                .request()
                .accept(MediaType.SERVER_SENT_EVENTS)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(body))) {

            return getStreamedError(response);
        }
    }

    private String getCreateUrl() {
        return RESOURCE_PATH.formatted(baseURI);
    }

    private List<ChatCompletionResponse> getStreamedEntities(Response response) {
        var entities = new ArrayList<ChatCompletionResponse>();
        try (var inputStream = response.readEntity(CHUNKED_INPUT_STRING_GENERIC_TYPE)) {
            String chunk;
            while ((chunk = inputStream.read()) != null) {
                // Strip "data: " prefix if present (SSE format)
                String jsonChunk = chunk.startsWith("data: ") ? chunk.substring(6) : chunk;
                // Skip [DONE] marker
                if (!"[DONE]".equals(jsonChunk)) {
                    entities.add(JsonUtils.readValue(jsonChunk, CHAT_COMPLETION_RESPONSE_TYPE_REFERENCE));
                }
            }
        }
        return entities;
    }

    private List<ErrorMessage> getStreamedError(Response response) {
        var errorMessages = new ArrayList<ErrorMessage>();
        try (var inputStream = response.readEntity(CHUNKED_INPUT_STRING_GENERIC_TYPE)) {
            String chunk;
            while ((chunk = inputStream.read()) != null) {
                // Strip "data: " prefix if present (SSE format)
                String jsonChunk = chunk.startsWith("data: ") ? chunk.substring(6) : chunk;
                // Skip [DONE] marker
                if (!"[DONE]".equals(jsonChunk)) {
                    errorMessages.add(JsonUtils.readValue(jsonChunk, ERROR_MESSAGE_TYPE_REFERENCE));
                }
            }
        }
        return errorMessages;
    }
}
