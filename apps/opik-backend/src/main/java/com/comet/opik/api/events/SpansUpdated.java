package com.comet.opik.api.events;

import com.comet.opik.api.SpanUpdate;
import com.comet.opik.infrastructure.events.BaseEvent;
import jakarta.annotation.Nullable;
import lombok.Getter;
import lombok.NonNull;
import lombok.experimental.Accessors;

import java.util.Set;
import java.util.UUID;

@Getter
@Accessors(fluent = true)
public class SpansUpdated extends BaseEvent {
    private final @NonNull Set<UUID> traceIds;
    private final @NonNull Set<UUID> spanIds;
    private final @NonNull SpanUpdate spanUpdate;
    // Null for a batch update, whose spans can belong to several projects.
    private final @Nullable UUID projectId;
    // Can be null or blank: consumers fall back to workspaceId.
    private final @Nullable String workspaceName;

    public SpansUpdated(@NonNull Set<UUID> traceIds, @NonNull Set<UUID> spanIds, @NonNull SpanUpdate spanUpdate,
            @Nullable UUID projectId, @NonNull String workspaceId, @NonNull String userName,
            @Nullable String workspaceName) {
        super(workspaceId, userName);
        this.traceIds = traceIds;
        this.spanIds = spanIds;
        this.spanUpdate = spanUpdate;
        this.projectId = projectId;
        this.workspaceName = workspaceName;
    }
}
