# Database Migration Patterns

## Migration Locations

- **MySQL**: `apps/opik-backend/src/main/resources/liquibase/db-app-state/migrations/`
- **ClickHouse**: `apps/opik-backend/src/main/resources/liquibase/db-app-analytics/migrations/`

## Table Naming

Always use **plural** names for database tables: `traces`, `spans`, `feedback_scores`, `datasets`, `experiments` (not `trace`, `span`, `feedback_score`).

## Before Writing a New Table

Choose the store first ([storage.md](storage.md)). Then the PR states:

- **Volume and growth**: rows per what, bytes per row, growth as an order of magnitude or a relative figure, never
  absolute production figures (see [storage.md](storage.md#volume-and-retention)). Unbounded growth needs retention
  or a `TTL` matching the longest reader's look-back.
- **Every query on the table**: filters, grouping, order and frequency, each checked against the key, partitions and
  indexes (`EXPLAIN`).
- **Deletion**: how rows go with their trace or project, wired in the same PR (see [storage.md](storage.md#deletion)).

Before numbering a migration, check that no open PR adds one with the same number (`gh pr list`, then the changed
files of PRs touching the migrations folder).

## Column Rules

- Workspace-scoped tables lead their key or index with `workspace_id`, as in
  [SKILL.md](SKILL.md#workspace-isolation): `(workspace_id, project_id, ...)`.
- MySQL: a column every writer sets is `NOT NULL`, and its record field `@NonNull`; nullable-but-never-null pushes
  null checks into readers. A purely optional column may stay `NULL`.
- ClickHouse: new tables and new columns aren't `Nullable`; a `Nullable` column blocks the review. Absent values use a
  sentinel: `0`, `NaN`, the epoch for times, empty for strings and ids, translated at the DAO boundary as
  `SentinelTranslation` does for `traces_local_v2` and `spans_local_v2`. Time columns are `DateTime64`, since
  `DateTime` saturates at 2106.
- Past events are `Instant` in Java and `TIMESTAMP(6)` in MySQL. A future instant (an expiry, a scheduled run) is
  `DATETIME(6)` in UTC, since `TIMESTAMP` ends at 2038-01-19. `LocalDate`/`DATE` only for future dates and schedules.
- Use `DEFAULT CURRENT_TIMESTAMP(6)` only when the database must set the current time itself (audit columns).
- `VARBINARY(n)` and `CHAR(n)` accept shorter values: add `CHECK (LENGTH(x) = n)` or validate in the mapper when the
  length is fixed.

## Liquibase Format

```sql
--liquibase formatted sql
--changeset author:000001_description
--comment: Brief description of the migration

-- Your SQL here

```

**Always end with empty line.**

## MySQL Migration Example

```sql
--liquibase formatted sql
--changeset john.doe:000001_add_user_table
--comment: Create users table with authentication fields

CREATE TABLE users (
    id              CHAR(36)     NOT NULL,
    workspace_id    VARCHAR(150) NOT NULL,
    name            VARCHAR(255) NOT NULL,
    email           VARCHAR(255) NOT NULL,
    last_login_at   TIMESTAMP(6) NULL,
    created_at      TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_by      VARCHAR(100) NOT NULL DEFAULT 'admin',
    last_updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_by VARCHAR(100) NOT NULL DEFAULT 'admin',
    CONSTRAINT users_pk PRIMARY KEY (id)
);

-- Index for email lookups within a workspace (frequent login queries)
CREATE INDEX idx_users_workspace_id_email ON users(workspace_id, email);

```

## ClickHouse Migration Example

```sql
--liquibase formatted sql
--changeset john.doe:000001_add_analytics_table
--comment: Create analytics events table

CREATE TABLE IF NOT EXISTS analytics_events ON CLUSTER '{cluster}' (
    id              FixedString(36)                                                 CODEC(ZSTD(1)),
    workspace_id    String                                                          CODEC(ZSTD(3)),
    event_type      Enum8('unknown' = 0, 'view' = 1, 'click' = 2) DEFAULT 'unknown' CODEC(ZSTD(1)),
    created_at      DateTime64(6, 'UTC') DEFAULT now64(6)                           CODEC(Delta, ZSTD(1)),
    last_updated_at DateTime64(6, 'UTC') DEFAULT now64(6)                           CODEC(Delta, ZSTD(1)),
    id_at           DateTime64(0, 'UTC') MATERIALIZED UUIDv7ToDateTime(toUUID(id))  CODEC(Delta, ZSTD(1))
)
ENGINE = ReplicatedReplacingMergeTree(
    '/clickhouse/tables/{shard}/${ANALYTICS_DB_DATABASE_NAME}/analytics_events',
    '{replica}',
    last_updated_at
)
PARTITION BY toYYYYMM(id_at)
ORDER BY (workspace_id, event_type, id);

```

## Backward Compatibility

A migration works with both the previous and the new release, since pods of both run during a rolling upgrade and an
app rollback runs the previous release on the new schema.

- Expand, then contract: add the new column or table first, ship the code that uses it, and drop or rename what it
  replaces in a later release.
- A new MySQL `NOT NULL` column has a default; a new ClickHouse column has a `DEFAULT` the previous release's inserts
  can rely on.
- Never rename or drop a column, or narrow a type, that the previous release still reads or writes.

## Rollback: Additive vs In-Place Changes

The kind of change decides whether a rollback is allowed:

- **Additive / structural changes → provide a rollback** that undoes them (new table → `DROP TABLE`, new column → `DROP COLUMN`, new index → `DROP INDEX`). Dropping what was just added is safe.
- **In-place changes to an existing column → rollback MUST be empty (`--rollback empty`)**: enum modify/rename, type or precision changes, default/codec changes. Reverting them (1) often reintroduces the bug the migration fixed, and (2) is lossy or fails once new data is written under the new definition — they are effectively irreversible.

```sql
-- ✅ Additive change → real rollback
ALTER TABLE events ON CLUSTER '{cluster}' ADD COLUMN IF NOT EXISTS source String DEFAULT '';
--rollback ALTER TABLE events ON CLUSTER '{cluster}' DROP COLUMN IF EXISTS source;

-- ✅ In-place enum change → empty rollback
ALTER TABLE events ON CLUSTER '{cluster}' MODIFY COLUMN level Enum8('TRACE' = 0, 'INFO' = 2, 'WARN' = 3, 'ERROR' = 4);
--rollback empty

-- ❌ In-place enum change → reverting reintroduces the old (buggy) label and breaks rows already written
--rollback ALTER TABLE events ON CLUSTER '{cluster}' MODIFY COLUMN level Enum8('TRACE' = 0, 'INFO' = 2, 'WARM' = 3, 'ERROR' = 4);
```

Always declare an intentionally empty rollback explicitly as `--rollback empty` (see `000029_add_thread_enum_value_to_feedback_scores.sql`) — never just omit it.

## Rollback Dependency Order

Rollback statements run in the order they appear. When columns have dependencies (e.g. a `MATERIALIZED` column that references another column), **drop dependent columns first** — the reverse of creation order.

```sql
-- Forward: create base column, then materialized column
ALTER TABLE t ADD COLUMN IF NOT EXISTS description String DEFAULT '';
ALTER TABLE t ADD COLUMN IF NOT EXISTS description_hash UInt64 MATERIALIZED xxHash64(description);

-- ❌ BAD - drops base column before its dependent materialized column
--rollback ALTER TABLE t DROP COLUMN IF EXISTS description;
--rollback ALTER TABLE t DROP COLUMN IF EXISTS description_hash;

-- ✅ GOOD - drops materialized (dependent) column first, then base column
--rollback ALTER TABLE t DROP COLUMN IF EXISTS description_hash;
--rollback ALTER TABLE t DROP COLUMN IF EXISTS description;
```

This applies to any dependency chain: `MATERIALIZED`, `ALIAS`, indexes referencing columns, etc.

## ClickHouse Gotchas

- **Always use** `ON CLUSTER '{cluster}'` for distributed operations
- **Engine**: Use `ReplicatedReplacingMergeTree` for deduplication, `ReplicatedMergeTree` for audit/logs
- **ORDER BY**: Include workspace_id first, then logical groupings

## Index Comments

Always explain why an index exists. Every size or behaviour claim in a migration comment is measured or cited, never
estimated, and stated as a relative figure or order of magnitude, never an absolute production figure:

```sql
-- ❌ BAD - No explanation
CREATE INDEX idx_users_created_at ON users(created_at);

-- ✅ GOOD - Explains purpose
-- Index for user registration analytics (used in monthly reports)
CREATE INDEX idx_users_created_at ON users(created_at);
```
