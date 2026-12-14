--liquibase formatted sql
--changeset andriidudar:000134_create_dashboard_seeds_table
--comment: Record which built-in dashboards were seeded for a project, so each is created once (OPIK-9552)

CREATE TABLE dashboard_seeds (
    workspace_id VARCHAR(150) NOT NULL,
    project_id CHAR(36) NOT NULL,
    seed_key VARCHAR(50) NOT NULL,
    dashboard_id CHAR(36) NOT NULL,
    created_by VARCHAR(100) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT dashboard_seeds_pk PRIMARY KEY (workspace_id, project_id, seed_key)
);

--rollback DROP TABLE IF EXISTS dashboard_seeds;
