--liquibase formatted sql
--changeset yaroslavb:000133_drop_topic_projects_first_failed_at_embed_model
--comment: Topics: drop the unused topic_projects columns first_failed_at and embed_model (OPIK-9435)

-- Since 2.4.9 (migration 000131) no code reads or writes either column: the pause reads last_failed_at, the retries
-- read failed_runs and run_finished_at, and topic_vectors.embed_model records which model made each vector. Needs
-- 2.4.9 or later deployed before this release: earlier releases still read and write both columns.
ALTER TABLE topic_projects
    DROP COLUMN first_failed_at,
    DROP COLUMN embed_model;

--rollback ALTER TABLE topic_projects ADD COLUMN embed_model VARCHAR(64) NULL AFTER other_vectors;
--rollback ALTER TABLE topic_projects ADD COLUMN first_failed_at TIMESTAMP(6) NULL AFTER failed_runs;

