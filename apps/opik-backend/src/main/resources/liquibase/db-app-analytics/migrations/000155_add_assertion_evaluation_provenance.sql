--liquibase formatted sql
--changeset opik:000155_add_assertion_evaluation_provenance
--comment: Store verified trial and judge context with each assertion verdict

ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.assertion_results ON CLUSTER '{cluster}'
    ADD COLUMN IF NOT EXISTS verdict_origin Enum8('unknown' = 0, 'evaluated' = 1, 'judge_error' = 2) DEFAULT 'unknown' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS evaluation_version_id String DEFAULT '' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS evaluation_fingerprint String DEFAULT '' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS expected_assertions String DEFAULT '' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS trial_experiment_id String DEFAULT '' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS trial_dataset_item_id String DEFAULT '' CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS trial_ordinal Int32 DEFAULT -1 CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS trial_runs UInt32 DEFAULT 0 CODEC(ZSTD(1)),
    ADD COLUMN IF NOT EXISTS trial_pass_threshold UInt32 DEFAULT 0 CODEC(ZSTD(1));

--rollback ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.assertion_results ON CLUSTER '{cluster}' DROP COLUMN IF EXISTS verdict_origin, DROP COLUMN IF EXISTS evaluation_version_id, DROP COLUMN IF EXISTS evaluation_fingerprint, DROP COLUMN IF EXISTS expected_assertions, DROP COLUMN IF EXISTS trial_experiment_id, DROP COLUMN IF EXISTS trial_dataset_item_id, DROP COLUMN IF EXISTS trial_ordinal, DROP COLUMN IF EXISTS trial_runs, DROP COLUMN IF EXISTS trial_pass_threshold;
