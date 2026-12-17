package com.comet.opik.domain;

import com.comet.opik.infrastructure.db.UUIDArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.Set;
import java.util.UUID;

@RegisterArgumentFactory(UUIDArgumentFactory.class)
interface EvaluationStarterDismissalDAO {

    // Dismissing twice is the same as once.
    @SqlUpdate("""
            INSERT IGNORE INTO evaluation_starter_dismissals (workspace_id, project_id, created_by)
            VALUES (:workspaceId, :projectId, :userName)
            """)
    void create(@Bind("workspaceId") String workspaceId, @Bind("projectId") UUID projectId,
            @Bind("userName") String userName);

    @SqlUpdate("""
            DELETE FROM evaluation_starter_dismissals
            WHERE workspace_id = :workspaceId AND project_id = :projectId
            """)
    void delete(@Bind("workspaceId") String workspaceId, @Bind("projectId") UUID projectId);

    @SqlUpdate("DELETE FROM evaluation_starter_dismissals WHERE workspace_id = :workspaceId AND project_id IN (<projectIds>)")
    void deleteByProjectIds(@Bind("workspaceId") String workspaceId,
            @BindList("projectIds") Set<UUID> projectIds);

    @SqlQuery("""
            SELECT COUNT(*) > 0 FROM evaluation_starter_dismissals
            WHERE workspace_id = :workspaceId AND project_id = :projectId
            """)
    boolean exists(@Bind("workspaceId") String workspaceId, @Bind("projectId") UUID projectId);
}
