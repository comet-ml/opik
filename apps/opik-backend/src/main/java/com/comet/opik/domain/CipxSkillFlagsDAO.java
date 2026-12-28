package com.comet.opik.domain;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.Records;
import com.comet.opik.utils.AsyncUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.StreamSupport;

/** Reads cipx_session_skill_flags, which cost-api's skill flags pass writes. */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class CipxSkillFlagsDAO {

    private static final String FLAGGED_WORKSPACE_PROJECTS = """
            SELECT workspace_id, project_id
            FROM cipx_session_skill_flags FINAL
            WHERE is_deleted = 0
            AND analyzed_at >= parseDateTime64BestEffort({from:String}, 6, 'UTC')
            AND analyzed_at < parseDateTime64BestEffort({to:String}, 6, 'UTC')
            GROUP BY workspace_id, project_id
            ORDER BY workspace_id, count() DESC, project_id
            LIMIT {max_projects:UInt32} BY workspace_id
            SETTINGS log_comment = 'skill_flags_workspace_projects_in_range'
            """;

    private final @NonNull Client client;

    /**
     * The projects with live flags analyzed in [{@code from}, {@code to}). Reads every workspace on purpose, for the
     * nightly sweep: it returns ids only. Each project starts a run that Comet pays for, and a company's devices can
     * create projects, so a workspace gets at most {@code maxProjectsPerWorkspace}, the most flagged first. FINAL
     * drops a flag that a re-run marked is_deleted.
     */
    public Flux<FlaggedWorkspaceProject> findFlaggedWorkspaceProjects(@NonNull Instant from, @NonNull Instant to,
            int maxProjectsPerWorkspace) {
        return AsyncUtils.usingClickHouseFuture(
                () -> client.queryRecords(FLAGGED_WORKSPACE_PROJECTS,
                        Map.<String, Object>of("from", from.toString(), "to", to.toString(), "max_projects",
                                maxProjectsPerWorkspace)),
                CipxSkillFlagsDAO::toProjects, Schedulers.boundedElastic())
                .flatMapIterable(Function.identity());
    }

    private static List<FlaggedWorkspaceProject> toProjects(Records records) {
        return StreamSupport.stream(records.spliterator(), false)
                .map(row -> FlaggedWorkspaceProject.builder()
                        .workspaceId(row.getString("workspace_id"))
                        .projectId(UUID.fromString(row.getString("project_id").trim()))
                        .build())
                .toList();
    }
}
