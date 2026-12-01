---
name: opik-backend
description: Java backend patterns for Opik. Use when working in apps/opik-backend, designing APIs, database operations, or services.
---

# Opik Backend

## Rules Reviewers Flag Most

Reviewers ask for these in almost every large backend PR. Check each one against your diff before you push.
Each link has the why and a good/bad example.

1. Give each type the narrowest visibility. A type used outside its host class goes in its own file. See
   [code-structure.md](code-structure.md#narrowest-visibility).
2. Define each constant, limit and helper once. Reference it; never copy its literal or alias it. See
   [code-structure.md](code-structure.md#one-definition-per-value).
3. Add code, config keys and constants in the same PR as their first production caller. See
   [code-structure.md](code-structure.md#code-ships-with-its-first-caller).
4. One DAO owns every statement on a table ([mysql.md](mysql.md#one-dao-per-table)). Never lock another domain's
   rows ([mysql.md](mysql.md#dont-lock-another-domains-rows)).
5. In a `Mono`/`Flux` chain, pass values down the chain. No state created before the chain, filled in one step and
   read in another, and no `.subscribe()` inside a chain. See
   [reactive-threading](../reactive-threading/SKILL.md#data-flows-down-the-chain).
6. Retry with `retryWhen` and a `RetryUtils` spec; if none fits the source, add one there. See [Retries](#retries).
7. Test services, jobs and DAOs that touch storage black box on real storage. Don't mock `TransactionTemplate`,
   `Handle` or DAOs there. See [testing.md](testing.md#test-behaviour-black-box).
8. Add nothing to production code for tests: no test-only constructors, overloads or wider visibility. See
   [testing.md](testing.md#no-test-seams-in-production-code).
9. In tests, write expected contract outputs (metric attribute values, error codes) as literals, never as the
   production constant. See [testing.md](testing.md#contract-values-are-literals).
10. Don't test config bean-validation annotations. See [testing.md](testing.md#dont-test-config-annotations).

## Architecture

- **Layered**: Resource → Service → DAO (never skip layers)
- **DI**: Guice modules, constructor injection with `@Inject`
- **Databases**: MySQL (metadata, transactional) + ClickHouse (analytics, append-only)
- **Structure**: visibility, shared definitions and when code may land: [code-structure.md](code-structure.md)

## Naming Conventions

### Plural Names (Resources, Tests, URLs, DB Tables)

- **Resource classes**: `TracesResource`, `SpansResource`, `DatasetsResource` (not `TraceResource`)
- **Resource test classes**: `TracesResourceTest`, `SpansResourceTest`, `DatasetsResourceTest` (not `TraceResourceTest`)
- **URL paths**: `/v1/private/traces`, `/v1/private/spans` (not `/v1/private/trace`)
- **DB table names**: `traces`, `spans`, `feedback_scores` (not `trace`, `span`, `feedback_score`)

### Singular Names (DAO, Service)

- **DAO classes**: `TraceDAO`, `SpanDAO`, `DatasetDAO` (not `TracesDAO`)
- **Service classes**: `TraceService`, `SpanService`, `DatasetService` (not `TracesService`)

```java
// ✅ GOOD
@Path("/v1/private/traces")
public class TracesResource { }

// ✅ GOOD - DAO and Service use singular
public class TraceDAO { }
public class TraceService { }

// ✅ GOOD - test classes match plural resource name
public class TracesResourceTest { }

// ❌ BAD - singular test class
public class TraceResourceTest { }

// ❌ BAD - singular resource/URL
@Path("/v1/private/trace")
public class TraceResource { }

// ❌ BAD - plural DAO/Service
public class TracesDAO { }
public class TracesService { }
```

## Lombok Conventions

### Records and DTOs

- Always annotate records/DTOs with `@Builder(toBuilder = true)`
- Use builders (not constructors) when instantiating records
- For **internal records** (built programmatically, never validated by Bean Validation), use Lombok `@NonNull` on required fields — it generates a runtime null check at construction
- For **request-body DTOs** validated via `@Valid` cascade (Jakarta validators like `@NotNull`/`@NotBlank`/`@Size`), use Jakarta annotations only — do **not** stack `@NonNull` on top. Bean Validation already enforces the contract at the API boundary; doubling up is redundant noise

```java
// ✅ GOOD - internal record, Lombok @NonNull
@Builder(toBuilder = true)
record MyData(@NonNull UUID id, @NonNull String name, String description) {}

MyData data = MyData.builder()
        .id(id)
        .name(name)
        .build();

// ✅ GOOD - request-body DTO, Jakarta validators only
@Builder(toBuilder = true)
public record MyRequest(
        @NotNull UUID id,
        @NotBlank String name,
        @NotNull @Size(min = 1, max = 1000) @Valid List<MyItem> items) {}

// ❌ BAD - plain constructor (positional mistakes, less readable)
new MyData(id, name, null);

// ❌ BAD - @Builder without toBuilder
@Builder
record MyData(UUID id, String name) {}

// ❌ BAD - stacking @NonNull and @NotNull on the same field
public record MyRequest(@NonNull @NotNull UUID id) {}
```

### Primitives Over Boxed Types

Use a primitive (`int`, `long`, `boolean`) wherever the value is always present. Keep a boxed type
only when `null` means something the primitive's default can't express. Use the same type for the
same kind of value across a model: two counters of one kind shouldn't be `Long` and `Integer`.

```java
// ✅ GOOD - always present; 0 already means "not retrying"
record Status(State state, int attempt, int maxAttempts) {}

// ❌ BAD - boxed for no reason, and mismatched types for the same kind of counter
record Status(State state, Long attempt, Integer maxAttempts) {}
```

### Dependency Injection

- Use `@RequiredArgsConstructor(onConstructor_ = @Inject)` instead of manual constructors

```java
// ✅ GOOD
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class MyService {
    private final @NonNull DependencyA depA;
    private final @NonNull DependencyB depB;
}

// ❌ BAD - boilerplate constructor
public class MyService {
    private final DependencyA depA;
    @Inject
    public MyService(DependencyA depA) {
        this.depA = depA;
    }
}
```

### Interfaces

- Don't put validation annotations (`@NonNull`) on interface method parameters
- Keep interfaces free of implementation details

```java
// ✅ GOOD
interface MyService {
    void process(String workspaceId, UUID promptId);
}

// ❌ BAD - validation on interface
interface MyService {
    void process(@NonNull String workspaceId, @NonNull UUID promptId);
}
```

## Critical Gotchas

### Reactive Threading

After any async I/O call (ClickHouse, Redis, an async HTTP or AWS client), code runs on that client's thread. Blocking
or I/O calls (MySQL, S3 and other AWS services, sync HTTP) and heavy CPU must move off it: follow the [reactive-threading](../reactive-threading/SKILL.md) skill.

### StringTemplate Memory Leak

```java
// ✅ GOOD
var template = TemplateUtils.newST(QUERY);

// ❌ BAD - causes memory leak via STGroup singleton
var template = new ST(QUERY);
```

### List Access

```java
// ✅ GOOD
users.getFirst()
users.getLast()

// ❌ BAD
users.get(0)
users.get(users.size() - 1)
```

### SQL Query Construction

**Never build a query out of Java string operations.** No `+`, no `String.format` /
`.formatted(...)`, no `StringBuilder`, no `MessageFormat`, no `String.join` over clauses. A
query is declared once as a text block, and everything that varies goes through exactly one of
two mechanisms:

| What varies | Mechanism |
|-------------|-----------|
| A **value** — id, name, timestamp, list of ids | `:placeholder` + `.bind("placeholder", value)` |
| A **fragment** — predicate, sort clause, projected column, CTE | StringTemplate `<if(x)>…<endif>`, `<else>`, `<x>` + `template.add("x", …)` |

Why: interpolating values is the SQL-injection surface, and interpolating fragments hides which
query a DAO actually runs — the declaration site stops being readable, and callers drift apart
over time.

```java
// ✅ GOOD - text block, values bound, structure via StringTemplate
@SqlQuery("""
        SELECT * FROM datasets
        WHERE workspace_id = :workspace_id
        <if(name)> AND name like concat('%', :name, '%') <endif>
        """)

// ❌ BAD - string concatenation
@SqlQuery("SELECT * FROM datasets " +
        "WHERE workspace_id = :workspace_id " +
        "<if(name)> AND name like concat('%', :name, '%') <endif> ")
```

A predicate that differs between callers is a **fragment**, so it belongs in the template — not
in a `%s` slot the caller fills in:

```java
// ❌ BAD - caller splices the predicate in
private static final String TOKEN_USAGE_NAMES_TEMPLATE = """
        SELECT DISTINCT name FROM (
            SELECT usage FROM spans FINAL
            WHERE workspace_id = :workspace_id
            AND %s
        ) ...
        """;

static String tokenUsageNames(String projectPredicate) {
    return TOKEN_USAGE_NAMES_TEMPLATE.formatted(projectPredicate);
}

// caller: tokenUsageNames("project_id IN :project_ids")

// ✅ GOOD - both shapes live in the template, the caller picks one
private static final String TOKEN_USAGE_NAMES = """
        SELECT DISTINCT name FROM (
            SELECT usage FROM spans FINAL
            WHERE workspace_id = :workspace_id
            <if(project_ids)> AND project_id IN :project_ids <endif>
            <if(project_id)> AND project_id = :project_id <endif>
        ) ...
        """;

var template = TemplateUtils.newST(TOKEN_USAGE_NAMES);
template.add("project_ids", true);
...
statement.bind("project_ids", projectIds.toArray(new UUID[0]));
```

A fragment that genuinely can't be enumerated in the template — a user-chosen sort field or
filter clause — must be produced by the allow-listed builders (`SortingQueryBuilder`,
`FilterQueryBuilder`), never assembled from raw request strings.

`.formatted(...)` stays correct for log and exception messages. The rule is about SQL text only.

Some `%s` query templates predate this rule. Don't copy them and don't add new ones.

### Immutable Collections

```java
// ✅ GOOD
Set.of("A", "B", "C")
List.of(1, 2, 3)
Map.of("key", "value")

// ❌ BAD
Arrays.asList("A", "B", "C")
```

### Generating UUIDs

Generate each id with the type its field expects, through `IdGenerator`, not a raw generator. Opik
entity ids (traces, spans, experiments, datasets, ...) are time-ordered UUIDv7: ClickHouse sort keys
and the UUIDv7 week bounds (see [streaming.md](streaming.md)) depend on ids rising with time.

Known v4 exceptions: workspace ids, which the auth service issues, and opaque random values that no
table sorts on (OAuth tokens and client ids, correlation and query ids).

```java
// ✅ GOOD - production code: the injected IdGenerator
UUID id = idGenerator.generateId();

// ✅ GOOD - tests: the same interface, from the test factory instead of injection
private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
UUID id = ID_GENERATOR.generateId();

// ❌ BAD - random v4 for an entity id
UUID id = UUID.randomUUID();

// ❌ BAD - raw generator instead of IdGenerator
UUID id = Generators.timeBasedEpochGenerator().generate();
```

### JSON Serialization

Use the `JsonUtils` helpers. They wrap Jackson's checked exceptions in `UncheckedIOException`, so no
try/catch is needed. `JsonUtils.getMapper()` is legacy; don't add new callers.

```java
// ✅ GOOD
String json = JsonUtils.writeValueAsString(status);
Status status = JsonUtils.readValue(json, Status.class);

// ❌ BAD - legacy mapper access plus hand-written checked-exception handling
try {
    return JsonUtils.getMapper().writeValueAsString(status);
} catch (JsonProcessingException e) {
    throw new UncheckedIOException(e);
}
```

## Comments

Write a method-level comment as Javadoc (`/** ... */`), not `//` above the signature, especially on
protected extension points, where it documents the contract for overriders. Inline `//` comments
stay for the *why* of a specific line.

## API Design

- **Query parameters that accept lists**: Use plural names from the start (e.g., `exclude_category_names` not `exclude_category_name`). Starting with a singular name and later adding a plural variant results in two redundant query params on the same endpoint. Plural names are backward-compatible since they work for both single and multiple values.
- **Optional query parameters**: don't annotate `@QueryParam` parameters with `@Nullable`; none of the backend's query params are. A `@QueryParam` without `@NotNull` or `@DefaultValue` is already optional and arrives as `null` when omitted. Document what omitting it means in its `@Schema(description = ...)`. `@Nullable` stays appropriate on API models and on internal methods, including private helpers inside resource classes.

### User-Named Resources (name length)

A name longer than its column fails the INSERT with `MysqlDataTruncation` and surfaces as a 500. Every create and update/rename of a user-named resource must bound it:

1. **One constant per name, matching its column**: `public static final int NAME_MAX_LENGTH = 150;` on the resource model (e.g. `Project.NAME_MAX_LENGTH`), referenced everywhere the limit applies. Check the column width in the migration; not every name column is 150.
2. **Validate declaratively** on the create **and** the update/rename request models, and on every field that creates the resource implicitly (e.g. `project_name` on traces/spans/datasets): `@Size(max = Project.NAME_MAX_LENGTH, message = "cannot exceed {max} characters")`. `@Size` is published as `maxLength` in the OpenAPI spec and reaches the generated SDKs.
3. **Don't wrap it in a composed constraint annotation**: swagger-core ignores constraints on the composing annotation, so the spec loses `maxLength` (and any `pattern` it carried). Repeat `@Size` with the shared constant instead.
4. **Normalize the same way on every path**: if one path strips the name, all paths that store or look it up must strip it too, otherwise the same name maps to two resources.
5. **Service-level guard only for paths that bypass bean validation** (OpenTelemetry, internal callers), counting the same way as those paths.
6. **Test** create and rename with a `max + 1` name (422) and with exactly `max` (accepted).

## Configuration

- **Consider making tunables configurable.** A timeout, TTL, size or limit that operators may need
  to tune goes in the module's config class and `config.yml` with an env var and a default, rather
  than a constant. This matters most when it depends on existing settings, so the two are tuned
  together instead of drifting apart.
- **Require it.** Mark object fields `@NotNull`; a primitive field can't be null, so it needs
  nothing. Add `@Valid` on nested config objects so their constraints run too.
- **Bound it.** Give each value a lower bound and, where one makes sense, an upper bound:
  `@Min`/`@Max`, `@MinDuration`/`@MaxDuration`. Size the upper bound to what the setting costs
  (Redis or DB memory, heap, connections), since it's the most an operator can push it to.
- **Check upgrades.** A new validation must still pass with the shipped defaults (`java -jar target/opik-backend-*.jar check config.yml`).
- **Keep `config-test.yml` identical to `config.yml`**, comments included (`# Default:` /
  `# Description:`). The only differences: literal values instead of `${ENV:-default}`
  placeholders, and a comment on any value that deliberately differs for tests.

## Error Handling

### Use Jakarta Exceptions

Throw a standard exception before creating a custom one. Add a subclass only when no standard type
carries the meaning, and keep it a subclass of the standard exception so callers see the same
status and body.

```java
throw new BadRequestException("Invalid input");
throw new NotFoundException("User not found: '%s'".formatted(id));
throw new ConflictException("Already exists");
throw new InternalServerErrorException("System error", cause);
```

### Retries

Retry with Reactor `retryWhen` and a spec from `RetryUtils`. Each spec retries only the errors that can pass on a
second try, with backoff:

| Source | Spec |
|--------|------|
| ClickHouse | `RetryUtils.handleClickHouseErrors(maxAttempts, minBackoff, maxBackoff)` |
| HTTP client | `RetryUtils.handleHttpErrors(maxAttempts, minBackoff, maxBackoff)` |
| MySQL deadlock | `RetryUtils.handleOnDeadLocks()` |
| Dropped connection (`SocketException`, pool shut down) | `RetryUtils.handleConnectionError()` |
| A call with a deadline and your own retryable predicate | `RetryUtils.untilDeadline(...)` |
| Any other source | No spec yet: add one to `RetryUtils` with an explicit filter, not at the call site |

Why: a bare `Retry.backoff(...)` has no filter, so it retries permanent errors (bad SQL, a memory limit, a 4xx)
through every backoff before they surface. A hand-written loop has no jitter and no cap.

Retry a write only when a repeat collapses, for example on a ReplacingMergeTree key. A retried write can land twice
(see the Javadoc of `handleClickHouseErrors`).

```java
// ✅ GOOD - retries only transient ClickHouse errors
return dao.findByIds(workspaceId, ids)
        .retryWhen(RetryUtils.handleClickHouseErrors(3, Duration.ofMillis(200), Duration.ofSeconds(2)));

// ❌ BAD - retries every error, permanent ones included
return dao.findByIds(workspaceId, ids).retryWhen(Retry.backoff(3, Duration.ofMillis(500)));

// ❌ BAD - hand-written retry loop
private Flux<Row> find(Set<UUID> ids, int attempt) {
    return dao.findByIds(workspaceId, ids).onErrorResume(e -> attempt < 3
            ? Mono.delay(Duration.ofMillis(500)).thenMany(find(ids, attempt + 1))
            : Flux.error(e));
}
```

The "Retrying a blocking source" example in the [reactive-threading](../reactive-threading/SKILL.md) skill shows
where a retry runs, with a bare `Retry.backoff`. In real code, pass a `RetryUtils` spec there.

### Error Response Classes

- Simple: `io.dropwizard.jersey.errors.ErrorMessage`
- Complex: `com.comet.opik.api.error.ErrorMessage`
- **Never create new error message classes**

## Logging

### Format Convention

```java
// ✅ GOOD - values in single quotes
log.info("Created user: '{}'", userId);
log.error("Failed for workspace: '{}'", workspaceId, exception);

// ❌ BAD - no quotes
log.info("Created user: {}", userId);
```

### Value Placement

Put the message first and the interpolated values at the **end** of the sentence, as a trailing
`name '{}'` list. This keeps a stable literal prefix that stays greppable during a production
debugging session — a message whose values are interleaved has no fixed substring to search for.

Applies to `log.*` format strings and to exception messages built with `.formatted(...)`.

```java
// ✅ GOOD - literal prefix first, values trailing
log.warn("Alert name is required, workspaceId '{}'", workspaceId);
log.debug("Webhook delivery failed, id '{}', status '{}'", eventId, status);
throw new DestinationGuardException("destination has no valid host, url '%s'".formatted(url));

// ❌ BAD - values interleaved, no greppable prefix
log.debug("Webhook '{}' failed with status '{}'", eventId, status);
throw new DestinationGuardException("destination '%s' has no valid host".formatted(url));
```

### Never Log

- Emails, passwords, tokens, API keys
- PII, personal identifiers
- Database credentials

## Reference Files

- [code-structure.md](code-structure.md) - Type visibility, one definition per value, code ships with its caller
- [clickhouse.md](clickhouse.md) - ClickHouse query patterns
- [mysql.md](mysql.md) - TransactionTemplate patterns
- [testing.md](testing.md) - PODAM, naming, assertion patterns
- [migrations.md](migrations.md) - Liquibase format for MySQL/ClickHouse
- [permissions.md](permissions.md) - `@RequiredPermissions` annotation guidance for endpoints
- [streaming.md](streaming.md) - Cursor-stream endpoints: request record, resource, DAO ordering and cursor, tests
- [reactive-threading](../reactive-threading/SKILL.md) skill - Which thread each step runs on; `Offload.blocking/cpu/blockingEach` for blocking calls, CPU steps and streams
