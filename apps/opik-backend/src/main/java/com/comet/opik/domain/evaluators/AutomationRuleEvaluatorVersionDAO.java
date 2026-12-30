package com.comet.opik.domain.evaluators;

import com.comet.opik.infrastructure.db.UUIDArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.stringtemplate4.UseStringTemplateEngine;

import java.util.Set;
import java.util.UUID;

@RegisterArgumentFactory(UUIDArgumentFactory.class)
interface AutomationRuleEvaluatorVersionDAO {

    /** Copies the judge's stored config under its current version. An existing copy is left as it is. */
    @SqlUpdate("""
            INSERT INTO automation_rule_evaluator_versions
                (workspace_id, rule_id, version, code, created_at, created_by)
            SELECT rule.workspace_id, evaluator.id, evaluator.version, evaluator.code,
                   evaluator.last_updated_at, evaluator.last_updated_by
            FROM automation_rule_evaluators evaluator
            JOIN automation_rules rule ON rule.id = evaluator.id
            WHERE evaluator.id = :ruleId AND rule.workspace_id = :workspaceId
            ON DUPLICATE KEY UPDATE rule_id = automation_rule_evaluator_versions.rule_id
            """)
    void saveCurrentVersion(@Bind("ruleId") UUID ruleId, @Bind("workspaceId") String workspaceId);

    @SqlQuery("""
            SELECT EXISTS(
                SELECT 1
                FROM automation_rule_evaluator_versions
                WHERE workspace_id = :workspaceId AND rule_id = :ruleId
            )
            """)
    boolean hasVersions(@Bind("ruleId") UUID ruleId, @Bind("workspaceId") String workspaceId);

    @SqlUpdate("""
            DELETE FROM automation_rule_evaluator_versions
            WHERE workspace_id = :workspaceId AND rule_id IN (<ruleIds>)
            """)
    @UseStringTemplateEngine
    void deleteByRuleIds(@BindList("ruleIds") Set<UUID> ruleIds, @Bind("workspaceId") String workspaceId);
}
