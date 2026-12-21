package com.comet.opik.domain;

import com.comet.opik.api.OptimizationStudioConfig;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Request message for Optimization Studio jobs sent to Python optimizer service via Redis RQ.
 * <p>
 * This message is enqueued to the Python backend worker and contains all necessary
 * information to execute an optimization job using the Opik SDK.
 * <p>
 * Note: The Python SDK requires workspace NAME (not ID) for authentication.
 * The workspace ID is also provided for use in log storage paths.
 * <p>
 * The user's Opik API key travels only encrypted, see {@link OptimizationJobCredentialEncryptor}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Builder(toBuilder = true)
public record OptimizationStudioJobMessage(
        @NonNull UUID optimizationId,
        @NonNull String workspaceId,
        @NonNull String workspaceName,
        @NonNull OptimizationStudioConfig config,
        String opikApiKeyEnc,
        String projectName) {

    @Override
    public String toString() {
        return """
                OptimizationStudioJobMessage{optimizationId=%s, workspaceId='%s', workspaceName='%s', \
                opikApiKeyEnc='*******', projectName='%s'}""".formatted(optimizationId, workspaceId, workspaceName,
                projectName);
    }

    /** Hand-declared so that Lombok's toString, which would print the config and the credential, isn't. */
    public static class OptimizationStudioJobMessageBuilder {
        @Override
        public String toString() {
            return "OptimizationStudioJobMessageBuilder{optimizationId=%s, workspaceId='%s'}".formatted(optimizationId,
                    workspaceId);
        }
    }
}
