# HTTP Clients and External Services

Read before calling an external or internal service over HTTP, or replacing an existing client. Thread pools and
cancellation are in [reactive.md](reactive.md); settings in [config.md](config.md).

## Building the client

- Build Jersey clients through the shared factory (`HttpModule.buildClient`) and the app's `MetricRegistry`. Never
  hand-copy `jerseyClient` settings into a second client.
- Create the client once, not per call (see [reactive.md](reactive.md#schedulers-and-pools)).
- Timeouts, retries, body caps and pool sizes come from the service's own config block.

## User-supplied destinations

A destination a user can influence (a URL, host or base URL they set, or a URL found in trace or media data) can point
the backend at its own network. Every call to one goes through `DestinationGuard`:

- Where the destination is saved, validate it then and turn a refusal into a 400, as `ProviderBaseUrlGuard` does;
  `DestinationGuardException` has no dedicated mapper, so the catch-all renders it as a 500.
- Check again on every call, at connect time: set `DestinationGuardDnsResolver.PROPERTY` on the request through the
  shared Jersey client, or build the OkHttp client with `DestinationGuardDns`. A save-time check alone passes a host
  whose DNS answer changes later.
- Don't follow redirects (`ClientProperties.FOLLOW_REDIRECTS` false, OkHttp `followRedirects(false)`): a redirect
  carries the request's headers and credentials to a destination nobody saved. A flow that must follow one resolves
  every hop through the guard and sends no credential to another host.
- Each feature has its own guard setting, `strict` by default in `config.yml`, the Helm chart and docker-compose, and
  pinned in `deployment/helm_chart/opik/tests/destination_guard_defaults_test.yaml`. `relaxed` is an operator's
  opt-in for deployments whose destinations live on a private network.
- If the request carries a credential, give the feature a scheme setting too (`plaintext_or_tls` or `https_only`), as
  webhooks and LLM providers have with `destinationScheme`, and justify its default in the setting's comment in
  `config.yml`.
- A refusal names the user's input, never the address it resolved to.
- Test with the guard in strict mode (`config-test.yml` relaxes most guards), as `StrictDestinationGuardResourceTest`
  does: a loopback, private or link-local destination is refused on save and on call. `DestinationGuardRebindingTest`
  covers a DNS answer that changes after the check.
- Precedents: `WebhookHttpClient`, `RemoteMediaInliner`, `ProviderBaseUrlGuard`, `CustomLlmModule`.

Calls to services the operator configures (the auth service, inference, the Python backend) don't take a user's
destination and need no guard.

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
