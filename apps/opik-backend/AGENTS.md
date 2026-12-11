# Repository Guidelines

## Scope & Inheritance

- This file contains backend-specific guidance only.
- Follow `../../AGENTS.md` for shared monorepo workflow, PR, and security policy.

## Project Structure & Module Organization

`apps/opik-backend` is the Java backend module in the Opik monorepo.

- Source: `apps/opik-backend/src/main/java`
- Tests: `apps/opik-backend/src/test/java`
- Resources: `apps/opik-backend/src/main/resources`
- Migrations/config: `apps/opik-backend/data-migrations` and local runtime scripts (`scripts/`)
- **Changing the `traces` or `spans` ClickHouse schema requires the topology-aware DDL pattern** — read
  `docs/cutover-table-schema-ddl.md` first. Both are mid-migration to partitioned successors, so a migration has to be
  correct against both the pre- and post-cutover layouts, and the ways of getting it wrong raise nothing at migration
  time.
- Related modules in the repository: `apps/opik-frontend`, `apps/opik-documentation`, `sdks/*`, `tests_end_to_end`, `deployment`

## Before Writing Backend Code

Read the `opik-backend` skill (`.agents/skills/opik-backend/SKILL.md`) and the topic files for what you're changing.
Reviews check the same files.

| Changing | Read |
|---|---|
| Any Java code | `SKILL.md` (Java style, SQL construction, logging, workspace isolation) |
| A service, component or records | `design.md` |
| Reactive flows, jobs, subscribers, thread pools | `reactive.md`, the `reactive-threading` skill (`.agents/skills/reactive-threading/SKILL.md`), and `streaming.md` for cursor streams |
| A new table, column, Redis key or S3 prefix | `storage.md`, then `migrations.md` |
| MySQL queries and transactions | `mysql.md` |
| ClickHouse queries and schema | `clickhouse.md`, then the `query-performance` skill to measure |
| A setting or `*Config` class | `config.md` |
| Calls to an external service or LLM | `http-clients.md` |
| A heavy method (per trace, per tick, request path) | `performance.md`, and the `metrics-instrumentation` skill |
| Endpoints and permissions | `permissions.md` |
| A filter field or `FieldType` | `filter-field-types.md` |
| Tests | `testing.md` |

Non-negotiables (each blocks a review):

- **Workspace isolation**: every query binds `workspace_id` (cluster-wide jobs excepted, see `SKILL.md` → Workspace
  Isolation), every Redis key includes it, shared queues can't let one workspace affect another, and endpoints verify
  id ownership.
- **Stateless services**: state lives in MySQL, ClickHouse or (if losable) Redis, not in service fields, which
  diverge across instances and are lost on restart.
- **No class dependency cycles**: move the shared piece so the dependency runs one way.
- **One execution model per flow**: reactive end to end; only entry points subscribe and own schedulers.
- **No blocking call on a reactive thread**: every shape in the "Critical" list of the `reactive-threading` skill.
- **SQL never assembled from strings**: values are bound, varying parts are template conditionals (`SKILL.md` → SQL
  Query Construction).
- **Tunables in `config.yml`**: with env vars, defaults only there, mirrored in `config-test.yml`.
- **New ClickHouse tables and columns**: a `CODEC` on every column, `PARTITION BY` on every table, no `Nullable`
  (sentinels instead), see `clickhouse.md`, `storage.md` and `migrations.md`.
- **MySQL query plans**: every new or changed query has an index serving it, with `EXPLAIN` evidence in the PR
  (`mysql.md`).
- **Secure defaults**: security-relevant settings ship strict; relaxing one is an operator opt-in (`config.md`).
- **SSRF guard**: every outbound call to a destination a user can influence goes through `DestinationGuard` on every
  call, follows no unchecked redirect and has its own guard setting, `strict` by default (`http-clients.md` →
  User-supplied destinations).
- **Public repository**: no customer names, workspace ids or production figures in code, comments, docs, PRs,
  commits or issues.

## Reactive Threading

When writing or reviewing a `Mono` or `Flux` chain, load the `reactive-threading` skill. Before opening the PR, run
its "Validate" steps.

- A blocking or I/O call that returns a plain value (S3 and other AWS SDK calls, JDBI, sync Redisson, `@Cacheable`
  getters, sync HTTP, file I/O) runs in its own `Offload.blocking(...)`.
- CPU that grows with the input runs in `Offload.cpu(...)`, never on `boundedElastic` or a client thread.
- Per-item blocking on a `Flux` (chunk writes, per-item S3 or lookups): one `resumeOriginal` (resource streams) or
  `Offload.blockingEach(...)` right before it.
- Never block on `ClickHouseWorker`, `chc-operation`, `redisson-netty` or `parallel`; `block()` only at the edge.
- An entry point (resource, job, subscriber, listener) runs its chain on its own scheduler and records it with
  `Offload.originalOn`. A resource chain ends in `.transform(Offload::subscribeOnOriginal)` then
  `.contextWrite(ctx -> setRequestContext(ctx, requestContext))`.
- Light work gets no hop.

## Build, Test, and Development Commands

See also `../../AGENTS.md#build-test-and-development-commands` for full monorepo commands.

- `./opik.sh --build` — launch full stack in Docker (full verification environment).
- `./opik.sh --verify` / `./opik.sh --stop` — health check and shutdown.
- `scripts/dev-runner.sh --be-only-restart` — local Java backend process mode with hot workflow.
- `scripts/dev-runner.sh --be-only-start` — start backend quickly without restart.
- `scripts/dev-runner.sh --build-be` — rebuild backend dependencies/artifacts only.
- `scripts/dev-runner.sh --lint-be` — run backend lint/format checks.
- `scripts/dev-runner.sh --migrate` — run DB migrations (MySQL + ClickHouse).
- `cd apps/opik-backend && mvn test` — unit/integration tests (includes testcontainers-backed suites).
- `cd apps/opik-backend && mvn spotless:apply` — apply Java formatting.

## Coding Style & Naming Conventions

- Backend follows a layered design: resource → service → DAO.
- Use constructor DI (`@Inject`) and existing Guice modules; keep layer boundaries intact.
- Java style follows Spotless defaults (format only changed files, avoid blanket reformatting).
- Use clear names, camelCase for methods/variables, PascalCase for classes.
- Prefer immutable collections (`List.of`, `Set.of`, `Map.of`) and logging with quoted values in structured logs.

## Testing Guidelines

- Frameworks: JUnit, Mockito, and Testcontainers under Maven test lifecycle.
- Test naming: `*Test.java` in `src/test/java` (use descriptive class names for integration boundaries).
- Add/adjust tests for changed behavior before PR, following `.agents/skills/opik-backend/testing.md` (black box
  first, which overrides the root "unit tests first" default).
- For cross-stack changes, validate locally with the backend running and required services (MySQL, ClickHouse, Redis) available.

## Agent Contribution Workflow

- This module is part of the Opik monorepo; follow the shared workflow in `../../AGENTS.md#agent-contribution-workflow`.
- Run backend format and test commands in this file before requesting review.

## Commit & Pull Request Guidelines

- Follow shared commit/PR policy in `../../AGENTS.md`.
- Backend-specific convention: use `[OPIK-####] [BE]` in commit/PR titles when applicable.

## Security & Configuration Tips

- Follow shared security policy in `../../AGENTS.md`.
- Backend-specific check: run migrations and verify `/healthcheck` after major backend changes.
