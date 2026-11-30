# Reactive Execution and Concurrency

Read before writing a flow with remote calls, a job, a subscriber or anything that uses a thread pool. Stream
endpoints have their own patterns in [streaming.md](streaming.md).

## One execution model per flow

- A flow with several remote calls is reactive end to end. A flow that switches between blocking and reactive per
  call hides where threads wait and can't use reactive concurrency or cancellation.
- Only entry points (resources, jobs, subscribers) subscribe. No `.block()` in services or DAOs.
- Periodic work is a job (`@DisallowConcurrentExecution`, plus a distributed lock when the work is cluster-wide).
  On-demand work (an event, a message) is a subscriber. Neither is ever a service.

## Schedulers and pools

Entry points own the pools their work runs on: they create, size and dispose them, and stop taking work before the
pool goes away. This keeps background work off the pools request handling depends on. `BaseRedisSubscriber` and its
workers scheduler are the precedent.

- Services and components have no lifecycle (`Managed`), hold no executor, never create, size or dispose a scheduler,
  and take none as a parameter or from the Reactor context.
- Each unit hops only for itself:

| Work | Pattern |
|---|---|
| Blocking call (JDBC, blocking client) | `Mono.fromCallable(call).subscribeOn(Schedulers.boundedElastic())` |
| CPU-heavy step | `Mono.fromCallable(step).subscribeOn(Schedulers.parallel())` |
| Non-blocking client (reactive Redis, async ClickHouse) | No hop |
| External service call | Inside that client's own pool |

- No `publishOn` in the middle of a chain; the next unit's own hop moves the work.
- Timers (`timeout`, `delay`, retry backoff) may stay on the default pool when only light work (map an error, log,
  record a metric) follows them; heavy work after them hops.
- No blocking call on Netty, Reactor `parallel` or shared HTTP client threads.
- Create pools, clients and `ObjectMapper`s once, never per call. A dedicated pool states why it exists and how it's
  sized, and registers metrics.

## Workspace and request context

- The entry point puts workspace and user into the Reactor context once (`contextWrite` with
  `AsyncUtils.setRequestContext`). Services, stores and ClickHouse DAOs read it with `deferContextual` or
  `AsyncUtils.makeMonoContextAware`/`makeFluxContextAware`.
- Don't thread `workspaceId` through every signature of a single-workspace flow: it spreads one fact over every layer
  and invites a mismatched pair. JDBI DAOs keep their bind parameter; cross-workspace code (planners, reconcilers)
  keeps the explicit parameter.
- `requestContext.get()` only on the request thread. Inside chains read the `RequestContext` keys from the Reactor
  context. Request-scoped side effects happen on the synchronous path.

## Mono and Flux

- An empty `Mono` means "no value". No `Mono<Optional<T>>`, which says it twice, unless absence must reach a later
  step as a value.
- A returned `Mono` is inert until subscribed: every call site composes it or, at an entry point, subscribes it.

## Cancellation

- A cancelled or timed-out call frees its thread and connection; know which resources outlive the cancel.
- Compose side effects in a chain's callbacks (`doOnCancel`, `doOnError`, `doFinally`, `flatMap`), for example with
  `usingWhen`, instead of calling `.subscribe()` there: a detached subscription is never awaited, bounded or seen
  failing.
- A fire-and-forget helper that subscribes is called only from non-reactive callers (event bus, synchronous code),
  with an explicit `contextWrite` and an error-logging consumer.
- React to the framework's cancel with `doOnCancel` on the unit's chain instead of a pod-held map of in-flight work;
  the map duplicates what the chain knows and is state in the service.

## Loops and caps

- Every paging, batch or retry loop checks that the cursor advanced and caps iterations at the expected count plus a
  margin. A deadline alone is not a guard: a stuck cursor re-reads the same data until it fires.
- A concurrency cap counts whole units of work (a run, a message, a request) where they're taken, not a step inside
  them. A unit holds its memory from start to end, so a step cap lets waiting units keep what they hold and a step
  rejected halfway wastes the work already done.
- Bound `flatMap` concurrency explicitly when the source size follows config or traffic (see
  [performance.md](performance.md)).
