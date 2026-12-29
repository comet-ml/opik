--liquibase formatted sql
--changeset avinahradau:000135_create_evaluation_starter_tables
--comment: Create the evaluation starter tables — one row per build or created set, and the projects whose users asked not to be offered starters

CREATE TABLE IF NOT EXISTS evaluation_starter_builds (
    id CHAR(36) NOT NULL,
    workspace_id VARCHAR(150) NOT NULL,
    project_id CHAR(36) NOT NULL,
    flow VARCHAR(20) NOT NULL,
    starter_id VARCHAR(50) NULL,
    harness VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL,
    goal VARCHAR(1000) NULL,
    proposal MEDIUMTEXT NULL,
    failure_reason VARCHAR(50) NULL,
    dataset_id CHAR(36) NULL,
    client_id VARCHAR(64) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_by VARCHAR(255) NOT NULL DEFAULT 'admin',
    last_updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT evaluation_starter_builds_pk PRIMARY KEY (id),
    INDEX evaluation_starter_builds_ws_project_idx (workspace_id, project_id),
    INDEX evaluation_starter_builds_ws_client_idx (workspace_id, client_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS evaluation_starter_dismissals (
    workspace_id VARCHAR(150) NOT NULL,
    project_id CHAR(36) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_by VARCHAR(255) NOT NULL DEFAULT 'admin',
    CONSTRAINT evaluation_starter_dismissals_pk PRIMARY KEY (workspace_id, project_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4;

--rollback DROP TABLE IF EXISTS evaluation_starter_dismissals;
--rollback DROP TABLE IF EXISTS evaluation_starter_builds;
