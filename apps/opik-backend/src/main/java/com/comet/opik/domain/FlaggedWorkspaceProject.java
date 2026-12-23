package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

@Builder(toBuilder = true)
public record FlaggedWorkspaceProject(@NonNull String workspaceId, @NonNull UUID projectId) {
}
