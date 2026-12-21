package com.comet.opik.domain;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.GenericRecord;
import com.comet.opik.utils.AsyncUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reads cipx_session_skill_flags (written by the skill flags pass), for the nightly skill reviews sweep. The sweep
 * spans every workspace by design: it only lists which (workspace, project) pairs have new flags.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class CipxSkillFlagsDAO {

    public record WorkspaceProject(@NonNull String workspaceId, @NonNull UUID projectId) {
    }

    // FINAL so a flag a re-run marked is_deleted no longer counts.
    private static final String FLAGGED_WORKSPACE_PROJECTS = """
            SELECT DISTINCT workspace_id, project_id
            FROM cipx_session_skill_flags FINAL
            WHERE is_deleted = 0
            AND analyzed_at >= parseDateTime64BestEffort({from:String}, 6, 'UTC')
            AND analyzed_at < parseDateTime64BestEffort({to:String}, 6, 'UTC')
            SETTINGS log_comment = 'skill_flags_workspace_projects_in_range'
            """;

    private final @NonNull Client client;

    public Mono<List<WorkspaceProject>> findFlaggedWorkspaceProjects(@NonNull Instant from, @NonNull Instant to) {
        return AsyncUtils.usingClickHouseFuture(
                () -> client.queryRecords(FLAGGED_WORKSPACE_PROJECTS,
                        Map.<String, Object>of("from", from.toString(), "to", to.toString())),
                records -> {
                    var pairs = new ArrayList<WorkspaceProject>();
                    for (GenericRecord row : records) {
                        pairs.add(new WorkspaceProject(row.getString("workspace_id"),
                                UUID.fromString(row.getString("project_id").trim())));
                    }
                    return List.copyOf(pairs);
                }, Schedulers.boundedElastic());
    }
}
