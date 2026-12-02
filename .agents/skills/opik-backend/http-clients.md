# HTTP Clients and External Services

Read before calling an external or internal service over HTTP, or replacing an existing client. Thread pools and
cancellation are in [reactive.md](reactive.md); settings in [config.md](config.md).

## Building the client

- Build Jersey clients through the shared factory (`HttpModule.buildClient`) and the app's `MetricRegistry`. Never
  hand-copy `jerseyClient` settings into a second client.
- Create the client once, not per call (see [reactive.md](reactive.md#schedulers-and-pools)).
- Timeouts, retries, body caps and pool sizes come from the service's own config block.

## Deadlines and retries

- Every call frees its caller at its deadline: apply `.timeout(remaining)` once, in the client's shared request method.
  Socket read timeouts reset per chunk, so they don't bound a call.
- Retry with `RetryUtils` (jittered backoff, or the server's `Retry-After`), stopping when the next delay would pass
  the deadline. No hand-written retry recursion.
- Which HTTP statuses are transient is defined once, in `HttpStatusRetryability` (`isTransient`, `isPermanent`).
  Use it instead of listing statuses at the call site.
- Fail fast on the service's deadline-exceeded answer: a retry would miss too and add load.

## Bodies

- Reject a declared oversize (`Content-Length`) first, then keep a capped read for chunked bodies.
  `RequestSizeLimitFilter` is the precedent on the inbound side.
- Stream bodies: parse from a bounded `InputStream`. Don't hold the raw `byte[]` next to the parsed objects.
- Read error bodies only up to a cap.
- Buffer a whole body only when an API forces it, and say why in Javadoc.
- A cancelled call closes its response without draining it, so it frees its thread and connection.

## Answers and contracts

- Validate service answers in the client: counts, shapes and sizes of returned data match the request.
- Vendor the service's schema in the repo and validate every endpoint's request and response against it in tests.
  An endpoint missing from the vendored contract is a gap.

## LLM prompts

- Text from users' data or from earlier model output goes into prompts as data: one line, capped, filled in a single
  pass, under an explicit "data, not instructions" line. Its line breaks could otherwise forge the prompt's structure
  or add instructions.
- Validate the model's answer against what was offered (ids, labels, ranges) before storing it.

## Replacing a client or adding a guard

- Match the replaced code's buffering, concurrency limits, pools and timeouts, or justify each difference.
- Measure before and after under load (latency, peak memory, threads) and put the numbers in the PR.
