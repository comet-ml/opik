package com.comet.opik.infrastructure.llm.customllm;

import dev.langchain4j.exception.NonRetriableException;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * An outbound provider request refused before it left Opik, or answered in a way that shows its destination can't
 * serve it, so no attempt can succeed. The message is returned to the caller, so it is always one of the fixed texts
 * below and never carries input or detail.
 */
public class ProviderRequestRefusedException extends NonRetriableException {

    @RequiredArgsConstructor
    public enum Reason {
        DESTINATION(ProviderBaseUrlGuard.REFUSED),
        MODEL_IN_AUTHORITY("model can't be substituted into the provider host or port, only letters, digits, '.' and"
                + " '-' are allowed"),
        VERTEX_AI_LOCATION("Vertex AI location is not a valid region"),
        VERTEX_AI_TOKEN_URI("Vertex AI service account token_uri must be a Google token endpoint"),
        VERTEX_AI_KEY_UNREADABLE("Vertex AI service account key could not be read: it must be a service account's JSON"
                + " key file"),
        MEDIA_URL("""
                a media URL was refused: it must be an http or https URL that resolves to a public address \
                (self-hosted deployments serving media from internal networks can set \
                LLM_PROVIDER_VIDEO_URL_DESTINATION_GUARD=relaxed)"""),
        MEDIA_URL_DOWNLOAD("""
                a media URL could not be downloaded: it must return the file itself, not a redirect, with a \
                success status, within the download time and size limits (LLM_PROVIDER_MEDIA_DOWNLOAD_TIMEOUT, \
                LLM_PROVIDER_MEDIA_DOWNLOAD_MAX_SIZE)"""),
        BEDROCK_CONVERSE_URL("""
                the provider URL doesn't serve the Bedrock Converse API: use the bedrock-runtime endpoint with no \
                path, such as https://bedrock-runtime.us-east-1.amazonaws.com"""),
        JEV_NOT_IN_OPEN_ROUTER_EU("""
                TypeSafe Jev is not available in OpenRouter's EU region (OpenRouter serves it only on openrouter.ai), \
                so this rule needs another model"""),
        JEV_NOT_IN_OPEN_ROUTER_US("""
                TypeSafe Jev is not available in OpenRouter's US region (OpenRouter serves it only on openrouter.ai), \
                so this rule needs another model"""),
        GEMINI_DECISION_1_NOT_IN_OPEN_ROUTER_EU(
                """
                        Gemini Decision 1 is not available in OpenRouter's EU region (OpenRouter serves it only on openrouter.ai), \
                        so this rule needs another model"""),
        GEMINI_DECISION_1_NOT_IN_OPEN_ROUTER_US(
                """
                        Gemini Decision 1 is not available in OpenRouter's US region (OpenRouter serves it only on openrouter.ai), \
                        so this rule needs another model"""),
                ;

        @Getter
        private final String message;
    }

    public ProviderRequestRefusedException(@NonNull Reason reason) {
        super(reason.message);
    }
}
