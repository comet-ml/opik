--liquibase formatted sql
--changeset yaroslavb:000131_drop_topic_projects_list_model_check
--comment: Topics: stop requiring embed_model on a saved list, so the code can stop writing it (OPIK-9435)

-- first_failed_at and embed_model are written but never read: the pause reads last_failed_at, the retries read
-- failed_runs and run_finished_at, and topic_vectors.embed_model records which model made each vector. The code stops
-- using both columns in this release; a later migration drops them, once no running release writes them.
ALTER TABLE topic_projects
    DROP CHECK topic_projects_list_model_chk;

-- Run only with the previous release's code: it writes embed_model on every save, the CHECK requires it.
--rollback UPDATE topic_projects SET embed_model = 'bge-small-en-v1.5' WHERE list_run_id IS NOT NULL AND embed_model IS NULL;
--rollback ALTER TABLE topic_projects ADD CONSTRAINT topic_projects_list_model_chk CHECK (list_run_id IS NULL OR embed_model IS NOT NULL);

