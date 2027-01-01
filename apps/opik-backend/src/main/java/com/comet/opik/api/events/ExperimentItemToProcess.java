package com.comet.opik.api.events;

import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.OpikPromptEntry;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.UUID;

@Builder(toBuilder = true)
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, include = JsonTypeInfo.As.PROPERTY, property = "@class")
public record ExperimentItemToProcess(
        @NonNull UUID batchId,
        @NonNull ExperimentExecutionRequest.PromptVariant prompt,
        @NonNull UUID datasetItemId,
        @NonNull UUID experimentId,
        @NonNull UUID datasetId,
        @Nullable UUID datasetVersionId,
        String versionHash,
        @NonNull String projectName,
        @NonNull String workspaceId,
        String workspaceName,
        @NonNull String userName,
        @NonNull List<UUID> allExperimentIds,
        List<OpikPromptEntry> opikPrompts,
        Boolean testSuite,
        List<UUID> selectedRuleIds,
        @Nullable String organizationId) implements OrganizationScopedMessage {

    /**
     * Null on messages published before regular datasets could run server-side, when every run was a test
     * suite. A rolling upgrade can hand such a message to a new consumer, so null keeps the old meaning.
     */
    public boolean isTestSuite() {
        return testSuite == null || testSuite;
    }

    @Override
    public OrganizationScopedMessage withOrganizationId(String organizationId) {
        return toBuilder().organizationId(organizationId).build();
    }
}
