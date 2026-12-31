--liquibase formatted sql
--changeset miguelg:000156_create_judge_score_versions
--comment: Create judge_score_versions, the score each version of an LLM judge gave (OPIK-9995)

-- authored_feedback_scores keeps only the latest score per name and author, so a judge's new answer replaces the one its
-- previous version gave. This table keeps one row per judge version, so its answers can be compared with people's.
--   * Every other score query stays on authored_feedback_scores and never has to choose between versions.
--   * Key: reads start from one judge of a project and mostly want its current version. rule_version goes first so they
--     skip the older ones, however many there are, then name, which has few distinct values, and trace_id last.
--   * The author is not in the key: if two people run the same version on a trace, only the last score is kept.
--   * Only trace judges write here. The trace-delete cascade and retention go by trace_id, and id_at and the partition
--     follow it, as in topic_vectors (000149).
--   * is_deleted is the ReplacingMergeTree soft-delete marker. Nothing sets it today: deletes are lightweight DELETEs.
--     It is in the engine now because engine parameters cannot be added by ALTER.
CREATE TABLE IF NOT EXISTS ${ANALYTICS_DB_DATABASE_NAME}.judge_score_versions ON CLUSTER '{cluster}'
(
    workspace_id    String                                          CODEC(ZSTD(3)),
    project_id      FixedString(36)                                 CODEC(ZSTD(1)),
    rule_id         FixedString(36)                                 CODEC(ZSTD(1)),
    rule_version    UInt32                                          CODEC(T64, ZSTD(1)),
    trace_id        FixedString(36)                                 CODEC(ZSTD(1)),
    id_at           DateTime64(0, 'UTC') MATERIALIZED UUIDv7ToDateTime(toUUID(trace_id)) CODEC(Delta, ZSTD(1)),
    name            String                                          CODEC(ZSTD(1)),
    value           Decimal(18, 9)                                  CODEC(ZSTD(1)),
    reason          String                                          CODEC(ZSTD(3)),
    author          String                                          CODEC(ZSTD(1)),
    last_updated_at DateTime64(6, 'UTC')   DEFAULT now64(6)         CODEC(Delta, ZSTD(1)),
    is_deleted      UInt8                  DEFAULT 0                CODEC(ZSTD(1))
)
ENGINE = ReplicatedReplacingMergeTree('/clickhouse/tables/{shard}/${ANALYTICS_DB_DATABASE_NAME}/judge_score_versions',
    '{replica}', last_updated_at, is_deleted)
PARTITION BY toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
ORDER BY (workspace_id, project_id, rule_id, rule_version, name, trace_id)
SETTINGS index_granularity = 8192;

--rollback DROP TABLE IF EXISTS ${ANALYTICS_DB_DATABASE_NAME}.judge_score_versions ON CLUSTER '{cluster}' SYNC;
