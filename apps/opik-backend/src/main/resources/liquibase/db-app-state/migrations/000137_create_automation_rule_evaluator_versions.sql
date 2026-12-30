--liquibase formatted sql
--changeset miguelg:000137_create_automation_rule_evaluator_versions
--comment: Number the config versions of LLM judges and keep a copy of each one (OPIK-9995)

-- One row per version of an LLM judge's config, the current one included, deleted with the judge. Judges saved before
-- their workspace had judge alignment have no rows until their config is next edited: until then, version 1 is the
-- config in automation_rule_evaluators. The table grows only when somebody edits a judge's config, so a judge has a
-- handful of rows, each the size of its `code`. Read and deleted by judge, through the primary key.
CREATE TABLE IF NOT EXISTS automation_rule_evaluator_versions
(
    workspace_id VARCHAR(150) NOT NULL,
    rule_id      CHAR(36)     NOT NULL,
    version      INT          NOT NULL,
    code         JSON         NOT NULL,
    created_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_by   VARCHAR(100) NOT NULL DEFAULT 'admin',

    CONSTRAINT automation_rule_evaluator_versions_pk PRIMARY KEY (workspace_id, rule_id, version)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

-- The version of the config in `code`. Only LLM judges of workspaces with judge alignment raise it. Added last: MySQL
-- commits each statement on its own, and unlike the table, the column can't be added again if a retry gets here twice.
ALTER TABLE automation_rule_evaluators ADD COLUMN version INT NOT NULL DEFAULT 1;

--rollback ALTER TABLE automation_rule_evaluators DROP COLUMN version;
--rollback DROP TABLE IF EXISTS automation_rule_evaluator_versions;

