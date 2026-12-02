# Choosing Storage and Planning the Data's Life

Read before adding a table, a column, a Redis key or an S3 prefix. Schema format and migration rules are in
[migrations.md](migrations.md); store-specific query rules are in [mysql.md](mysql.md) and
[clickhouse.md](clickhouse.md).

## Choose the store

Write down the data's profile first, then pick the store whose strengths match it. A store chosen for one dimension
("it's state, so MySQL") can be wrong on another (volume, write rate, retention).

| Dimension | Questions |
|---|---|
| Lifecycle | Temporary state of a running job? Current mutable state? Immutable record of something that happened? |
| Lifetime | Needed while a job runs, until the next run, as long as the parent lives, for days of debugging, forever? Can the store expire it itself (TTL, partition drop, key expiry)? |
| Volume and growth | Rows per what (trace, project, run, day)? Bytes per row? Total at the largest workspace today and in a year? Bounded or unbounded? |
| Write pattern | Append-only or update in place? Single rows or batches? How often? Concurrent writers? Atomic with other data? |
| Read pattern | Point lookup, time-range scan, aggregation, join with traces/spans? How often, on the request path or in a job? Whole set or a few rows? |
| Readers | Business logic, users (API/UI), only humans debugging, nobody? |
| Consistency | Read-your-write and uniqueness, or eventual latest-row-wins? |
| Deletion | With its trace or project, by retention, by TTL, never? Does the store make that cheap? |

| Store | Fits | Doesn't fit |
|---|---|---|
| Redis | Small, short-lived, hot data: locks, leases, running markers, caches keyed by version, counters. TTL built in. | Anything that must survive a flush or restart; large or unbounded data; history; queries beyond key lookups. |
| MySQL | Small-to-medium current state, one row per entity; updates in place; transactions and compare-and-set; uniqueness; point lookups; joins with other state tables. | High-volume per-trace data; large blobs on hot rows; unbounded append-only history; analytics over many rows. |
| ClickHouse | High-volume, append-mostly data: per-trace, per-span, per-event rows; time-range scans and aggregations; joins with traces; latest-row-wins; partition drops and `TTL`. | Frequent single-row updates or deletes; transactions; compare-and-set; uniqueness; small hot state read per request; strict read-your-write. |
| S3 | Large blobs and files; downloads; cheap long retention with lifecycle rules; write once, read rarely. | Queries, aggregations, small frequent reads, partial updates. |
| Metrics and structured logs | Monitoring and debugging data no code reads: counters, durations, outcomes, per-run summaries. | Anything business logic reads back or users must see per entity. |

Matching rules:

- Running marker, lock, lease → Redis with a TTL; expiry is the "abandoned" signal.
- Current per-entity state, transactional with other state → MySQL, one row per entity.
- High-volume per-trace data, append-only, latest-row-wins → ClickHouse, partitioned like traces.
- Monitoring or debugging history with no reader in code → metrics and structured logs.
- History users must see → a ClickHouse log table with a `TTL`, or S3.

## What not to store

- List each new table's or column's readers in non-test code. If only gauges, runbooks or tests read it, emit metrics
  and logs instead (see the `metrics-instrumentation` skill).
- A cleanup job whose only effect is on the table it cleans means the table shouldn't exist.
- Prefer the unfiltered operation over a column kept only to filter an internal endpoint.
- Keep only what code needs.

## Shape

- Design an entity's state as one table keyed once; several 1-1 tables sharing a key are one table.
- If every reader regroups child rows by parent, store the set on the parent.
- A set that is always replaced whole is one value, not delete-all then insert-all.
- Derived artifacts (embeddings, summaries, scores) store the model and version that produced them, so a model
  change is detectable.

## Write and read patterns

- Updates in place and compare-and-set → MySQL. Append-only, latest-wins → ReplacingMergeTree with readers deduping
  (see [clickhouse.md](clickhouse.md)).
- Uniqueness, compare-and-set, read-your-write → MySQL. Eventual latest-wins → ClickHouse.
- Every query has a key or index serving it; state the rows it reads on the largest project.
- Data that changes only on save and is re-read per tick goes through a cache keyed by its version.
- Data joined with traces or spans lives in ClickHouse. A cross-store join passes a bounded id list with a known cap.
- Redis holds locks, leases, markers and caches. State that must survive a flush lives in MySQL or ClickHouse.

## Volume and retention

- State in the PR: rows per what, bytes per row, size at the largest workspace today and in a year. Tables that grow
  with no real reader go unnoticed when nobody writes this down. In the public PR, give orders of
  magnitude only (no workspace ids, names or exact counts); exact figures go in the Jira ticket the PR links.
- Unbounded growth needs retention or a `TTL` matching the longest reader's look-back.
- Retention uses the store: ClickHouse partition drops aligned with the parent or `TTL`, Redis TTL, S3 lifecycle. Add a
  MySQL cleanup job only when nothing native fits, since it is housekeeping of its own to run and maintain.

## Deletion

- A new per-trace or per-project table is deleted with its parent in the same PR: wire it into the trace-delete path
  (`TraceDeletedListener`), the project-delete path (`ProjectDeletedListener`) and retention
  (`RetentionPolicyService`).
- Partition a per-trace ClickHouse table like traces so cascade and retention drop the same partitions.
