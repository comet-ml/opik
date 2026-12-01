import { test, expect } from '@e2e/fixtures';
import { guardRefusesInternalDestinations } from '@e2e/core/provider-keys';

/**
 * The status `POST /v1/private/chat/completions` reports for a provider that
 * never answered — opik#9386's `unansweredStatusOf`, which turns what used to be
 * a blanket 500 into a 502.
 *
 * The status is load-bearing well beyond this endpoint, which is why it is worth
 * pinning at two lines: `OnlineScoringStatusService.reasonOf` maps 502 to
 * `UNREACHABLE` and 504 to `TIMEOUT`, so the reason a user reads in a Playground
 * metric chip's tooltip is decided here. Nothing in the estate pins it today —
 * `playground-run-error.spec.ts`, `playground-dataset-run-failure.spec.ts` and
 * `playground-failed-run-output.spec.ts` all assert on what a failed run RENDERS
 * and never on the proxy's status, and `playground-provider-error-envelope.spec.ts`
 * pins the statuses a provider's own ENVELOPE implies, which is the other branch
 * of the same method.
 *
 * ## Three assertions, three different code paths
 *
 *   - **Blocking.** `ChatCompletionService.create()` throws
 *     `ServerErrorException(detail, 502, cause)` where it used to throw
 *     `InternalServerErrorException`, which structurally cannot carry a 502.
 *   - **Streaming.** A genuinely separate path, and the only one the Playground
 *     itself takes (`useCompletionProxyStreaming`): the HTTP status stays 200 and
 *     the code lands in the SSE `error` event's own `code` field, built by
 *     `getMessageHandler` independently of the throw above. The two have
 *     disagreed before — see the `test.fail()` in
 *     `playground-provider-error-envelope.spec.ts`, where the streaming branch
 *     loses a status the blocking branch recovers.
 *   - **Confinement.** A provider that DID answer must keep its own status. Both
 *     halves are asserted against a second provider answering a permanent 404,
 *     because a remap that fired on every failure would pass every assertion
 *     above while destroying the one thing a user can act on.
 *
 * Both providers fail in milliseconds and neither can ever bill: one refuses the
 * connection, the other 404s at routing.
 *
 * ## The 504 sibling is deliberately absent
 *
 * `unansweredStatusOf` also maps a timeout to 504, and that arm is unobservable
 * from a spec: the only timeout shape available is a blackholed address
 * (`createUnresponsive`), and `llmProviderClient.connectTimeout` is 60s with
 * `maxAttempts: 3` while an ingress typically gives up at 60s — so the proxy in
 * front answers its own HTML 504 before Opik produces its JSON one. Shortening
 * either clock is a deployment change. Asserting a 504 that came from nginx would
 * be worse than not asserting it.
 */

/** `ChatCompletionService.UNEXPECTED_ERROR_CALLING_LLM_PROVIDER`, verbatim. */
const GENERIC_MESSAGE = 'Unexpected error calling LLM provider';

/** The status an unanswered provider is reported as: `Response.Status.BAD_GATEWAY`. */
const UNREACHABLE_STATUS = 502;

/**
 * The status the 404-answering provider must carry through untouched.
 *
 * Recovered by `findProviderHttpStatus` from the provider's own reply, which is
 * a different recovery from the one under test — so a 404 arriving here means
 * `unansweredStatusOf` returned empty, i.e. the remap stayed confined to a
 * provider that never answered at all.
 */
const ANSWERED_STATUS = 404;

/** The frame the proxy closes an event stream with, whatever happened on it. */
const DONE_FRAME = '[DONE]';

/** One SSE error envelope, as `ErrorMessage(code, message)` serializes it. */
const errorFrame = (frame: string): { code: unknown; message: unknown } => {
  let parsed: unknown;
  try {
    parsed = JSON.parse(frame);
  } catch {
    throw new Error(`the stream's first frame is not JSON, so it carries no status: ${frame}`);
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    throw new Error(`the stream's first frame is not an error envelope: ${frame}`);
  }
  return parsed as { code: unknown; message: unknown };
};

test.describe('Playground — the status of a provider that never answered', { tag: ['@t2-cuj', '@area:playground'] }, () => {
  test(
    'an unreachable provider is reported as 502 on the blocking call and inside the SSE error event, and a provider that answered keeps its own status',
    { tag: ['@cap:playground.run-error-info'] },
    async ({ backendClient, testNamespace, providerKeys }) => {
      // SCOPE, stated plainly: this needs a provider whose connection is
      // REFUSED, and under the `strict` destination guard there is no such
      // provider to seed. `strict` refuses loopback and every RFC 1918, CGNAT and
      // link-local address on SAVE, and it refuses an unresolvable hostname on
      // save too (`DestinationGuard.lookup`), so `createUnreachable` falls back
      // to `PUBLIC_NOT_FOUND_BASE_URL` there — which ANSWERS, with a 404. The
      // documentation-reserved literals are stored but blackhole, which is a
      // timeout rather than a refusal and lands on the 504 arm this spec does not
      // assert. That is a property of the deployment, not an oversight, so say so
      // rather than passing vacuously against a provider that answered.
      //
      // The E2E workflows start Compose with the guard `relaxed`
      // (`end2end_suites_v2.yml`), which is where this runs.
      test.skip(
        guardRefusesInternalDestinations(),
        'a 502 needs a provider whose connection is refused, and the strict destination guard ' +
          'stores no such base_url — see guardRefusesInternalDestinations()',
      );
      test.setTimeout(180_000);

      const unreachableModel = await test.step('Seed a provider that refuses every connection', () =>
        providerKeys.createUnreachable({ providerName: `${testNamespace}-dead` }),
      );

      await test.step('The blocking call reports it as 502', async () => {
        const result = await backendClient.postChatCompletion({ model: unreachableModel });
        expect(
          result.status,
          'a provider that could not be reached is reported the way a gateway would report it',
        ).toBe(UNREACHABLE_STATUS);
        expect(
          result.message,
          'the status changed; the message a user reads did not',
        ).toContain(GENERIC_MESSAGE);
      });

      await test.step('The streaming call keeps its 200 and carries the 502 in the error event', async () => {
        const result = await backendClient.postChatCompletionStream({ model: unreachableModel });
        expect(
          result.status,
          'the streaming branch answers 200 before it knows the outcome, so the HTTP status ' +
            'says nothing about the failure',
        ).toBe(200);
        // By exhaustion rather than "an error frame is in there": one envelope
        // and the close, with nothing between them. A stream that also emitted a
        // completion chunk would render the failure as a reply — the regression
        // `playground-dataset-run-failure.spec.ts` guards at the page, asserted
        // here on the wire.
        expect(
          result.frames.length,
          `the stream is one error envelope and ${DONE_FRAME}, nothing else`,
        ).toBe(2);
        expect(result.frames.at(-1), 'the stream still closes cleanly').toBe(DONE_FRAME);

        const envelope = errorFrame(result.frames[0]!);
        expect(
          envelope.code,
          'the error event carries the status the blocking call reports, not the 500 a bare ' +
            'ErrorMessage(String) would default to',
        ).toBe(UNREACHABLE_STATUS);
        expect(envelope.message, 'and the same message').toContain(GENERIC_MESSAGE);
      });

      const answeringModel = await test.step(
        'Seed a second provider that answers a permanent 404',
        () => providerKeys.createPermanentlyFailing({ providerName: `${testNamespace}-answers` }),
      );

      await test.step('A provider that answered keeps its own status on both branches', async () => {
        // The confinement half. Without it every assertion above is also
        // satisfied by a build that reported 502 for any provider failure
        // whatsoever, which would overwrite the one piece of information a user
        // debugging a gateway has.
        const blocking = await backendClient.postChatCompletion({ model: answeringModel });
        expect(
          blocking.status,
          'the remap applies only to a provider that never answered — this one did',
        ).toBe(ANSWERED_STATUS);

        const streaming = await backendClient.postChatCompletionStream({ model: answeringModel });
        expect(streaming.status, 'the streaming branch still answers 200').toBe(200);
        expect(
          streaming.frames.length,
          `the stream is one error envelope and ${DONE_FRAME}, nothing else`,
        ).toBe(2);
        expect(
          errorFrame(streaming.frames[0]!).code,
          'the error event passes the provider’s own status through unchanged too',
        ).toBe(ANSWERED_STATUS);
      });
    },
  );
});
