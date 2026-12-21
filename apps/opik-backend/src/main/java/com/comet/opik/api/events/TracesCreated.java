package com.comet.opik.api.events;

import com.comet.opik.api.Trace;
import com.comet.opik.infrastructure.events.BaseEvent;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import lombok.experimental.Accessors;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Getter
@Accessors(fluent = true)
public class TracesCreated extends BaseEvent {
    private final @NonNull List<Trace> traces;
    /** The tags the thread registration of each trace adds to its thread, by trace id. */
    private final @NonNull Map<UUID, Set<String>> threadTagsByTraceId;
    // Resolved from RequestContext.WORKSPACE_NAME at publish time (TraceService). May be null/blank
    // for callers that don't carry it; consumers fall back to workspaceId.
    private final @Nullable String workspaceName;
    private final @Nullable String cipxDeviceId;
    private final @NonNull Mono<String> organizationId;
    private final @Nullable TestSuiteTrial testSuiteTrial;

    public TracesCreated(@NonNull List<Trace> traces, @NonNull String workspaceId, @NonNull String userName) {
        this(traces, workspaceId, userName, null);
    }

    public TracesCreated(@NonNull List<Trace> traces, @NonNull String workspaceId, @NonNull String userName,
            @Nullable String workspaceName) {
        this(traces, workspaceId, userName, workspaceName, null);
    }

    public TracesCreated(@NonNull List<Trace> traces, @NonNull String workspaceId, @NonNull String userName,
            @Nullable String workspaceName, @Nullable String cipxDeviceId) {
        this(traces, null, workspaceId, userName, workspaceName, cipxDeviceId, null, null);
    }

    @Builder(toBuilder = true)
    private TracesCreated(@NonNull List<Trace> traces, @Nullable Map<UUID, Set<String>> threadTagsByTraceId,
            @NonNull String workspaceId, @NonNull String userName, @Nullable String workspaceName,
            @Nullable String cipxDeviceId, @Nullable Mono<String> organizationId,
            @Nullable TestSuiteTrial testSuiteTrial) {
        super(workspaceId, userName);
        this.traces = traces;
        this.threadTagsByTraceId = threadTagsByTraceId == null ? Map.of() : threadTagsByTraceId;
        this.workspaceName = workspaceName;
        this.cipxDeviceId = cipxDeviceId;
        this.testSuiteTrial = testSuiteTrial;
        this.organizationId = organizationId == null ? Mono.empty() : organizationId;
    }

    public Set<UUID> projectIds() {
        return traces.stream()
                .map(Trace::projectId)
                .collect(Collectors.toSet());
    }
}
