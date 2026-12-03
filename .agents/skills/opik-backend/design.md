# Service Design and Cohesion

Read before adding a service, a component or a set of records. Execution model and schedulers are in
[reactive.md](reactive.md); Java style in [SKILL.md](SKILL.md#java-style).

## Service layer

- Services hold no state between calls: no `volatile` or mutable fields beyond injected dependencies, metrics and
  config, because a field diverges across instances and is lost on restart. State lives in MySQL or ClickHouse, or in
  Redis if it can be lost (see [storage.md](storage.md)).
- A service coordinates: read, call, write, return. Validation, math, error classification, time arithmetic,
  scheduling policy and key building are separate components, so each is testable alone.
- An algorithm owns its input preparation; the caller doesn't pre-shape data for it.
- A service or component with several of the jobs above gets split before another one lands on it. Size is a hint,
  not the rule: DAOs are long because of their query text.
- Control flow by return values: return a result type instead of threading `Atomic*`, flags or effect lists through
  calls, which hides the control flow. `Atomic*` only for state shared across threads.
- In streams, fold with `reduce`/`collect`; use collectors over hand-filled maps.
- No class dependency cycles: in a cycle neither class can be understood, tested or moved alone. A new A↔B
  dependency, direct or through other classes, is not allowed: move the shared piece to where the dependency runs one
  way.
- A stateless holder of constants, instruments or pure functions is a plain object or static utility, not a Guice
  `@Singleton`. Use DI only for classes that need injected dependencies, lifecycle or test replacement.
- No test-only constructors or seams: inject a `Clock` or other default through one binding that tests override, so
  tests run the production wiring. When no binding fits, mark the member Guava `@VisibleForTesting`, so it reads as a
  test seam rather than an API.

## Types

- Table rows: one record per table, in the feature's domain package.
- Internal DTOs: records in the domain package. Request and response types: the `api` package. Keeping the layers
  apart keeps what is stored, exchanged internally and exposed distinct. No `*DTO` suffix.
- No logic on rows. Encoding goes in a JDBI argument factory or column mapper; policies in the service that applies
  them.
- Request records hold only what callers set; fields the client always overwrites (request id, deadline) don't belong
  in them.
- One Java type per concept across records: see [SKILL.md](SKILL.md#primitives-over-boxed-types).
- Nested types follow [SKILL.md](SKILL.md#java-style): only `private` ones are allowed.
- A nested class never reaches `Outer.this`; give it its own dependencies or return values the owner records.

## Naming

- One noun per concept across class, config, enum values, metrics and logs; several nouns make readers look for
  differences that don't exist.
- Settle names before they reach stored enums or columns; renaming stored values needs a migration.

## One owner per decision

- Enablement (toggle, workspace allow-list, opt-in) lives in one service; callers ask it one question.
- A definition (name, limit, size, model) has one home, referenced elsewhere (see [config.md](config.md)).
- Before adding a constant, use a standard one when it exists: the JDK and the libraries already on the classpath
  (Jakarta, Guava, Apache Commons, HttpCore) cover most typical values, e.g. `StandardCharsets.UTF_8`,
  `MediaType.APPLICATION_JSON`, `HttpHeaders.RETRY_AFTER`, `Response.Status.TOO_MANY_REQUESTS`. Otherwise search for
  an existing domain one: `grep -rn '"the-value"\|THE_NAME' apps/opik-backend/src/main/java`.
- Don't redeclare an existing constant under a new name (`private static final int MAX_LENGTH =
  Project.NAME_MAX_LENGTH;`). Use `Project.NAME_MAX_LENGTH`.
- Compare against the named constant, not its encoding: `endTime.equals(SentinelTranslation.EPOCH_SENTINEL)`, not
  `endTime.toEpochMilli() == 0`.
- Depend on another feature's artifact through a shared constant or a startup check; a bare string breaks silently
  when that artifact changes.
- A rule implemented twice (Java and SQL, Java and Python, regex engines) has one owner and a test that runs each
  copy in its production engine. Keep one canonical serializer per format, since two drift silently.
- Fix data quality at the producer: if consumers filter a producer's output, make the producer reject it, so `done`
  means usable.

## Scope

- A generic loader, registry or framework needs a design doc before it lands (see the root `AGENTS.md`, Coding Style).
- Don't add an override, bypass or escape hatch no deployment sets: it skips review and nothing uses it.
- Store a mode flag only when the other mode can return something different; otherwise it is dead state to migrate.
- A sweep, reconciler or new entry point ships with its scheduler or caller in the same PR; without one it does
  nothing after merge.
- The same holds for every method, constant and config key a PR adds: it has a production caller in that PR, and
  tests don't count. A `config.yml` key lands with the code that reads it, so config never describes behaviour that
  isn't there yet. Before pushing, grep `apps/opik-backend/src/main/java` for each name you added: it needs a use
  besides its declaration.
- When you delete the last caller of a method, type or query, delete it in the same change.

## Failure handling

- An error while checking exists/alive/allowed never reads as yes. Retry transient errors, then skip, defer or fail.
- Prefer one conditional write over read-then-write (see [mysql.md](mysql.md#concurrency)).
