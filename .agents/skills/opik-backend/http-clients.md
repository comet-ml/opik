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
- Fail fast on the service's deadline-exceeded answer: a retry would miss too and add load.

## User-supplied destinations

A destination a user can influence (a URL, host or base URL they set, or a URL in trace or media data) goes through
`DestinationGuard`. Destinations only operators configure (internal services) don't need one.

- Check on save, so a refused address fails fast with a 400, and again at connect time on the guarded path:
  `DestinationGuardDnsResolver.PROPERTY` on the shared Jersey client, `DestinationGuardHttpClient` for OkHttp. A
  save-time check alone misses a DNS change after the save.
- Don't follow redirects (`ClientProperties.FOLLOW_REDIRECTS` set to `false`) unless each hop is checked again.
- Choose the scheme setting on purpose (`destinationScheme`).
- Give the call its own guard setting, defaulting to `strict`, in `config.yml`, the Helm chart and docker-compose,
  and cover it in the Helm defaults test (`deployment/helm_chart/opik/tests/destination_guard_defaults_test.yaml`).
- Add a test that a refused address is rejected.
- Precedents: `WebhookHttpClient`, `RemoteMediaInliner`, `ProviderBaseUrlGuard`.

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
