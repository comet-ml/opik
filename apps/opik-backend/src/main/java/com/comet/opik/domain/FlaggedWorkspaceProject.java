package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/** A project with skill flags, and the workspace it belongs to. */
@Builder(toBuilder = true)
public record FlaggedWorkspaceProject(@NonNull String workspaceId, @NonNull UUID projectId) {
}
