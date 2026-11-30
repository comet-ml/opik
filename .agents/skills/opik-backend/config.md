# Configuration

Read before adding a setting, a `*Config` class or a value that someone may need to tune. Files:
`apps/opik-backend/config.yml` and `apps/opik-backend/src/test/resources/config-test.yml`.

## What goes in config

- No hardcoded tunables. Retries, backoff, timeouts, TTLs, pool and executor sizes, rate limits, batch sizes and
  thresholds go in `config.yml` with an env var override.
- One definition per limit, name or size: the definition lives in `config.yml` (or the contract it comes from) and is
  referenced elsewhere. Don't restate it as a constant and again in `@Max(...)`.
- Query engine settings (`max_threads`, memory, row and time guards) are bound from the feature's config block, one
  block per workload, not inlined in SQL text (see [clickhouse.md](clickhouse.md)).
- A new `@Cacheable` name gets a TTL in the cache configuration (`CacheConfiguration`); no hand-rolled TTL maps.

## Where it goes

- Settings for a shared external service live in that service's own block, not under the first feature that used it.
- Env var names follow the block: block `fooBar.*` uses `FOO_BAR_*`. Don't borrow a prefix reserved for something
  else (for example toggles).

## `*Config` classes

- Defaults live only in `config.yml`. No field initializers in `*Config` classes; tests set values explicitly.
- List settings bind through a `@JsonDeserialize` deserializer shared by all lists, not a `String` plus `split`.
- Express relations between settings as `@AssertTrue` checks, or clamp a computed value to the downstream hard cap.
  A grace period covers at least three intervals of the thing it waits for.
- Validation maxima for timeouts are realistic values that fail fast on a typo, not type limits.
- Don't test that annotations or `@AssertTrue` work (see [testing.md](testing.md#what-not-to-test)).

## `config-test.yml`

- Mirror `config.yml` entry for entry, comments included. Note each test value that diverges and why.

## Settings shared with `apps/opik-python-backend`

- A setting both backends read uses one env var name, default, duration format and bounds in both.
