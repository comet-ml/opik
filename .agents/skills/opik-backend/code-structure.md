# Code Structure

Read this when you add a class, record, enum, constant, helper, config key or table. Class and constant names in the
examples are illustrative.

## Contents

- [Narrowest Visibility](#narrowest-visibility)
- [One Definition per Value](#one-definition-per-value)
- [Code Ships With Its First Caller](#code-ships-with-its-first-caller)

## Narrowest Visibility

Every class, record and enum gets the narrowest visibility its callers allow.

1. Make a type package-private when all its users are in its package. Start there, and widen only when a caller
   outside the package needs it.
2. Nesting is fine for a type that only its host class uses (`private`, or package-private). Move a type to its own
   file once any other class references it.
3. Members of an interface are implicitly `public`. Never nest a record in a DAO or service interface when code outside
   that interface uses it. Give it its own file.
4. A domain type never references a type nested in a DAO. Move the shared type to its own file.
5. Never declare two types with the same simple name in one package, nested types included.

Why: a `public` nested type becomes API of the package without anyone deciding so. Callers then depend on the host
class, refactors ripple, and a reviewer can't tell what is internal.

Check before you push: for each nested type you added, `grep -rn 'Host\.Nested' apps/opik-backend/src/main/java` must
show no use outside the host class. For each `public` type, a caller outside its package must exist.

```java
// ❌ BAD - public nested records, used by other classes in the package
public class ReportService {
    public record Window(Instant from, Instant to) {}
    public record Result(int written, int skipped) {}
}

// ✅ GOOD - nested, because the host is its only user
class ReportService {
    private record Batch(List<Row> rows) {}
}

// ✅ GOOD - shared by several classes: its own file, package-private
record ReportWindow(Instant from, Instant to) {}
```

```java
// ❌ BAD - nested in a DAO interface, so implicitly public, and used by the service
public interface ReportDAO {
    record Progress(UUID projectId, Instant cursor) {}
    int[] saveProgress(@BindMethods List<Progress> progress);
}
```

## One Definition per Value

Each domain constant (a limit, a size, a string code, an enum value, an error string) and each helper has exactly one
definition. Everything else references it. This is about domain values, not ordinary literals like `0`, `1` or `""`.

1. Before you add a domain constant or helper, search for an existing one:
   `grep -rn '"the-value"\|THE_NAME' apps/opik-backend/src/main/java`. Reference what you find.
2. Never copy a domain value that already has a name, and never alias a constant under a second name
   (`private static final int DIMENSIONS = Embedding.DIMENSIONS;`). This includes validation annotations: write
   `@Max(EmbedClient.MAX_BATCH_SIZE)`, not `@Max(256)`. An annotation needs a compile-time constant: a
   `static final` primitive or `String` set from a literal.
3. Compare against the named constant, not its encoding: `label != Clusters.OTHER` (where `OTHER = -1`), not
   `label >= 0`.
4. When a second class needs a private helper or constant set, move it to one shared place in that same PR. Don't
   copy it.
5. One limit has one owner. If a config key sets the limit, read it from the config; don't also define the number as
   a Java constant.

Why: copies drift. When one copy changes, the others keep passing tests and silently disagree.

Exception: in tests, expected contract outputs are literals on purpose. See
[testing.md](testing.md#contract-values-are-literals).

```java
// ❌ BAD - the literal copies the value of an existing enum constant
private static final String SOURCE_TAG = "sdk";

// ✅ GOOD
Source.SDK.getValue()
```

```java
// ❌ BAD - the annotation repeats the service limit as a literal
@Max(256) int embedBatchSize;

// ✅ GOOD - one definition, referenced by both
@Max(EmbedClient.MAX_BATCH_SIZE) int embedBatchSize;
```

## Code Ships With Its First Caller

Every method, constant, config key, column and table that a PR adds has a production caller in that PR.

1. In a stack of PRs, add each piece in the PR that first calls it from production code. Tests don't count as a
   caller.
2. A config key lands with the code that reads it, so `config.yml` never describes behaviour that isn't there yet.
3. When you delete the last caller of a method, type or query, delete it in the same change.

Why: a reviewer can't judge code with no caller, and code that ships ahead of its caller is unused if the later PR
changes direction.

Check before you push, for each name you added:

- Method: `grep -rn 'methodName(' apps/opik-backend/src/main/java` shows a caller besides the declaration.
- Constant: `grep -rn 'CONSTANT_NAME' apps/opik-backend/src/main/java` shows a use besides the declaration.
- Config key: the getter of its config field has a caller in `src/main/java`.
