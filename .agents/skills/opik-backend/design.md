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
- A class over ~300 lines, or with several of the jobs above, gets split before more lands on it.
- Control flow by return values: return a result type instead of threading `Atomic*`, flags or effect lists through
  calls, which hides the control flow. `Atomic*` only for state shared across threads.
- In streams, fold with `reduce`/`collect`; use collectors over hand-filled maps.
- No class dependency cycles: in a cycle neither class can be understood, tested or moved alone. A new A↔B
  dependency, direct or through other classes, is not allowed: move the shared piece to where the dependency runs one
  way.
- A stateless holder of constants, instruments or pure functions is a plain object or static utility, not a Guice
  `@Singleton`. Use DI only for classes that need injected dependencies, lifecycle or test replacement.
- No test-only constructors: inject a `Clock`, `Meter` or other default through one binding that tests override, so
  tests run the production wiring.

## Types

- Table rows: one record per table, in the feature's domain package.
- Internal DTOs: records in the domain package. Request and response types: the `api` package. Keeping the layers
  apart keeps what is stored, exchanged internally and exposed distinct. No `*DTO` suffix.
- No logic on rows. Encoding goes in a JDBI argument factory or column mapper; policies in the service that applies
  them.
- Request records hold only what callers set; fields the client always overwrites (request id, deadline) don't belong
  in them.
- One Java type per concept across records: don't mix `UUID` and `String`, or `long` and `int`, for the same value.
- Avoid nested classes. Only `private` nested types are allowed; anything non-private (exceptions, records in a
  method signature, enums) is a top-level class in its own file, so callers don't depend on `Host.Type` and it can be
  reused and tested alone.
- A nested class never reaches `Outer.this`; give it its own dependencies or return values the owner records.

## Naming

- One noun per concept across class, config, enum values, metrics and logs; several nouns make readers look for
  differences that don't exist.
- Settle names before they reach stored enums or columns; renaming stored values needs a migration.

## One owner per decision

- Enablement (toggle, workspace allow-list, opt-in) lives in one service; callers ask it one question.
- A definition (name, limit, size, model) has one home, referenced elsewhere (see [config.md](config.md)).
- Depend on another feature's artifact through a shared constant or a startup check; a bare string breaks silently
  when that artifact changes.
- A rule implemented twice (Java and SQL, Java and Python, regex engines) has one owner and a test that runs each
  copy in its production engine. Keep one canonical serializer per format, since two drift silently.
- Fix data quality at the producer: if consumers filter a producer's output, make the producer reject it, so `done`
  means usable.

## Scope

- A generic loader, registry or framework needs a design doc before it lands (see `.agents/rules/code-style.mdc`).
- Don't add an override, bypass or escape hatch no deployment sets: it skips review and nothing uses it.
- Store a mode flag only when the other mode can return something different; otherwise it is dead state to migrate.
- A sweep, reconciler or new entry point ships with its scheduler or caller in the same PR; without one it does
  nothing after merge.

## Failure handling

- An error while checking exists/alive/allowed never reads as yes. Retry transient errors, then skip, defer or fail.
- Prefer one conditional write over read-then-write (see [mysql.md](mysql.md#concurrency)).
