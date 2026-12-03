--liquibase formatted sql
--changeset yaroslavb:000154_add_skipped_to_ai_label_status
--comment: Add the skipped status to ai_label_status: traces never submitted because they have nothing to label (OPIK-9526)

-- Appending a value to an Enum8 changes only the table's metadata: existing parts are not rewritten.
ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.ai_label_status ON CLUSTER '{cluster}'
    MODIFY COLUMN status Enum8('done' = 2, 'failed' = 3, 'skipped' = 4) CODEC(ZSTD(1));

--rollback ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.ai_label_status ON CLUSTER '{cluster}' MODIFY COLUMN status Enum8('done' = 2, 'failed' = 3) CODEC(ZSTD(1));
