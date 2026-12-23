package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildStatus;
import com.comet.opik.api.EvaluationStarterFlow;
import com.comet.opik.infrastructure.db.UUIDArgumentFactory;
import com.comet.opik.utils.JsonUtils;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@RegisterRowMapper(EvaluationStarterBuildDAO.BuildRowMapper.class)
@RegisterArgumentFactory(UUIDArgumentFactory.class)
interface EvaluationStarterBuildDAO {

    String COLUMNS = """
            id, workspace_id, project_id, flow, starter_id, harness, status, goal, proposal, failure_reason,
            dataset_id, request_hash, created_at, created_by, last_updated_at
            """;

    @SqlUpdate("""
            INSERT INTO evaluation_starter_builds
                (id, workspace_id, project_id, flow, starter_id, harness, status, goal, proposal, dataset_id,
                created_by)
            VALUES (:id, :workspaceId, :projectId, :flow, :starterId, :harness, :status, :goal, :proposal,
                :datasetId, :userName)
            """)
    void create(@Bind("id") UUID id,
            @Bind("workspaceId") String workspaceId,
            @Bind("projectId") UUID projectId,
            @Bind("flow") String flow,
            @Bind("starterId") String starterId,
            @Bind("harness") String harness,
            @Bind("status") String status,
            @Bind("goal") String goal,
            @Bind("proposal") String proposal,
            @Bind("datasetId") UUID datasetId,
            @Bind("userName") String userName);

    // Only a build still in progress takes a report, so a late or repeated one changes nothing.
    @SqlUpdate("""
            UPDATE evaluation_starter_builds
            SET status = :status, starter_id = COALESCE(:starterId, starter_id), proposal = :proposal,
                failure_reason = :failureReason
            WHERE workspace_id = :workspaceId AND id = :id AND status = 'building'
            """)
    int report(@Bind("workspaceId") String workspaceId,
            @Bind("id") UUID id,
            @Bind("status") String status,
            @Bind("starterId") String starterId,
            @Bind("proposal") String proposal,
            @Bind("failureReason") String failureReason);

    // Only a ready build becomes a set, and only once. The proposal becomes what the user kept of it.
    @SqlUpdate("""
            UPDATE evaluation_starter_builds
            SET status = 'accepted', dataset_id = :datasetId, proposal = :proposal
            WHERE workspace_id = :workspaceId AND id = :id AND status = 'ready'
            """)
    int accept(@Bind("workspaceId") String workspaceId,
            @Bind("id") UUID id,
            @Bind("datasetId") UUID datasetId,
            @Bind("proposal") String proposal);

    @SqlUpdate("DELETE FROM evaluation_starter_builds WHERE workspace_id = :workspaceId AND project_id IN (<projectIds>)")
    void deleteByProjectIds(@Bind("workspaceId") String workspaceId,
            @BindList("projectIds") Set<UUID> projectIds);

    @SqlUpdate("""
            UPDATE evaluation_starter_builds
            SET client_id = :clientId, request_hash = :requestHash
            WHERE workspace_id = :workspaceId AND id = :id
            """)
    void setClientRequest(@Bind("workspaceId") String workspaceId,
            @Bind("id") UUID id,
            @Bind("clientId") String clientId,
            @Bind("requestHash") String requestHash);

    // The key a client sent with a create, so a repeat of that request finds what the first one made. The latest,
    // as a key is used again once its set is deleted.
    @SqlQuery("SELECT " + COLUMNS + """
            FROM evaluation_starter_builds
            WHERE workspace_id = :workspaceId AND client_id = :clientId AND status = 'accepted'
            ORDER BY id DESC
            LIMIT 1
            """)
    Optional<EvaluationStarterBuild> findAcceptedByClientId(@Bind("workspaceId") String workspaceId,
            @Bind("clientId") String clientId);

    @SqlQuery("SELECT " + COLUMNS + " FROM evaluation_starter_builds WHERE workspace_id = :workspaceId AND id = :id")
    Optional<EvaluationStarterBuild> findById(@Bind("workspaceId") String workspaceId, @Bind("id") UUID id);

    // A project holds a handful of sets created from starters: one per starter a user accepted.
    @SqlQuery("SELECT " + COLUMNS + """
            FROM evaluation_starter_builds
            WHERE workspace_id = :workspaceId AND project_id = :projectId AND status = 'accepted'
            ORDER BY id
            """)
    List<EvaluationStarterBuild> findAcceptedByProject(@Bind("workspaceId") String workspaceId,
            @Bind("projectId") UUID projectId);

    class BuildRowMapper implements RowMapper<EvaluationStarterBuild> {

        @Override
        public EvaluationStarterBuild map(ResultSet rs, StatementContext ctx) throws SQLException {
            String starterId = rs.getString("starter_id");
            String proposal = rs.getString("proposal");
            String datasetId = rs.getString("dataset_id");
            return EvaluationStarterBuild.builder()
                    .id(UUID.fromString(rs.getString("id")))
                    .workspaceId(rs.getString("workspace_id"))
                    .projectId(UUID.fromString(rs.getString("project_id")))
                    .flow(EvaluationStarterFlow.fromString(rs.getString("flow")))
                    .starterId(starterId == null ? null : EvaluationStarter.findById(starterId).orElse(null))
                    .harness(rs.getString("harness"))
                    .status(EvaluationStarterBuildStatus.fromString(rs.getString("status")))
                    .goal(rs.getString("goal"))
                    .proposal(proposal == null ? null : JsonUtils.getJsonNodeFromString(proposal))
                    .failureReason(rs.getString("failure_reason"))
                    .datasetId(datasetId == null ? null : UUID.fromString(datasetId))
                    .requestHash(rs.getString("request_hash"))
                    .createdAt(rs.getTimestamp("created_at").toInstant())
                    .createdBy(rs.getString("created_by"))
                    .lastUpdatedAt(rs.getTimestamp("last_updated_at").toInstant())
                    .build();
        }
    }
}
