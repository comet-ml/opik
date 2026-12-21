--liquibase formatted sql
--changeset petrot:000155_create_cipx_session_skill_flags
--comment: One row per skill-issue flag raised on a turn of an analysed session, written by the skill flags pass

-- A row exists only for a flag that passed its threshold; a re-run replaces the session's rows and marks vanished ones is_deleted.
CREATE TABLE IF NOT EXISTS ${ANALYTICS_DB_DATABASE_NAME}.cipx_session_skill_flags ON CLUSTER '{cluster}'
(
    workspace_id String                                CODEC(ZSTD(3)),
    project_id   FixedString(36)                       CODEC(ZSTD(1)),
    skill        String                                CODEC(ZSTD(1)),
    flag         LowCardinality(String)                CODEC(ZSTD(1)),
    session_id   String                                CODEC(ZSTD(1)),
    turn         UInt32                                CODEC(T64, ZSTD(1)),
    trace_id     FixedString(36)                       CODEC(ZSTD(1)),
    pass_version UInt16                                CODEC(T64, ZSTD(1)),
    analyzed_at  DateTime64(6, 'UTC') DEFAULT now64(6) CODEC(Delta, ZSTD(1)),
    is_deleted   UInt8 DEFAULT 0
)
ENGINE = ReplicatedReplacingMergeTree(
    '/clickhouse/tables/{shard}/${ANALYTICS_DB_DATABASE_NAME}/cipx_session_skill_flags',
    '{replica}',
    analyzed_at,
    is_deleted
)
ORDER BY (workspace_id, project_id, skill, flag, session_id, turn);

--rollback DROP TABLE IF EXISTS ${ANALYTICS_DB_DATABASE_NAME}.cipx_session_skill_flags ON CLUSTER '{cluster}';
