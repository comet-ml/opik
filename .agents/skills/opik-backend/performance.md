# Java-Side Performance and Memory

Read before writing a heavy method. SQL cost is measured with the `query-performance` skill; thread pools are in
[reactive.md](reactive.md).

## Heavy methods

A heavy method runs per trace, per tick, per run or on the request path, over data whose size is set by config or by
traffic: rendering payloads, a job tick (find, read, call, insert), a window read, a request-path decision, every
external call. Write down its resource profile before calling it fine:

| Resource | Questions |
|---|---|
| Memory | Peak per call × calls in flight (threads, `flatMap` concurrency)? What is held, for how long? Copies, buffering, boxing? Bounded by a fixed number, or by config or traffic? |
| CPU | How many times is the same data parsed, serialized, walked, hashed or copied? Work done and thrown away? Per-element overhead (boxing, regex)? |
| Threads | Which pool runs it, and is it sized for the work? Blocking calls on reactive or shared threads? Per-call executors or clients? |
| Time complexity | Loops in loops? O(n) work per step? Recomputing a total after each change? Lookups in lists instead of maps? |
| I/O | Rows and bytes read per query at the largest project? Round trips per item? Re-reads of unchanged data? |

## Memory

- Peak memory is per-call × in flight. Cap whichever grows with config or traffic: stream instead of `collectList()`,
  cap per chunk, bound concurrency.
- No `toBuilder()` per row in a loop to change one field.
- No `String` ↔ `byte[]` round trips, and no raw body kept beside its parsed form.
- No boxed collections (`List<Float>`, `List<Long>`) on hot paths; use primitive arrays.

## CPU

- Decide pruning and truncation before parsing; materialize lazily. Don't parse what you'll throw away.
- Each byte is parsed, serialized and walked at most once: parse once, compute sizes instead of serializing to
  measure, serialize once to send.
- Once a step deduplicates or merges data, pass that form downstream instead of recomputing per duplicate.
- State the time complexity of loops over data. No O(n) work per step of a loop or search; keep running totals; use
  maps over list scans.

## I/O

- No DAO call inside a loop over items; batch reads and writes.
- Read only the columns needed. Re-read only what changed (see [storage.md](storage.md#write-and-read-patterns)).

## Measure

- A Java performance claim carries before/after wall time, CPU and allocation on several input sizes, with outputs
  compared for equality.
- Benchmark with typical and worst-case data.
- Every new job phase or heavy method emits duration, size and outcome metrics, so a regression shows before a heap
  dump does (see the `metrics-instrumentation` skill).

## Libraries

- Before hand-writing an algorithm or utility, look for a library. Prefer what the backend already depends on, then
  well-known, widely used projects (for example Apache Commons, Guava, Jackson). A new dependency is
  Apache-2.0, MIT or BSD licensed (no GPL or AGPL, since Opik ships self-hosted), actively maintained, has no known
  unpatched vulnerabilities, a small footprint and an API that fits.
- Benchmark the candidates against ours and keep our own code only if the numbers say so: no code is better when
  performance is similar.

## Numeric hot loops

- Reductions use several accumulators combined in a fixed order; results stay deterministic and the JIT can pipeline
  them.
- Benchmark on both arm64 and x86, since deployments run on both and vectorization differs between them.
- No `jdk.incubator.*` APIs in production code: they need `--add-modules` and can change.
- Allocate large buffers once per call and reuse arrays fully overwritten each iteration; allocate rarely needed
  arrays inside their branch.
