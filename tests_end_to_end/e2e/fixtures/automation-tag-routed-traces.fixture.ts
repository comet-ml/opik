import { expect } from '@playwright/test';
import { test as baseTest } from './missing-trace-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';

export interface AutomationTagRoutedTracesRef {
  projectId: string;
  projectName: string;
  /** The trace-scope queue whose automation matches on {@link routedTag} alone. */
  queueId: string;
  queueName: string;
  /** The tag the queue's `tags contains` filter names. */
  routedTag: string;
  /** The tag the batch-mate carries instead, which no filter names. */
  otherTag: string;
  /** The trace carrying {@link routedTag}, which automation must route in. */
  matchingTraceId: string;
  /** Its batch-mate, carrying {@link otherTag}, which must stay out. */
  nonMatchingTraceId: string;
}

export interface AutomationTagRoutedTracesFixtures {
  automationTagRoutedTraces: AutomationTagRoutedTracesRef;
}

/**
 * A trace-scope annotation queue whose automation matches a NON-SCORE trace
 * filter, plus the pair of traces that decides whether it works — the half of
 * queue automation opik#9831 opened up and that nothing in the estate could
 * reach before.
 *
 * ## Why a fixture, and why it owns the queue as well as the traces
 *
 * Two reasons, and the ordering is the first of them.
 *
 * **The queue has to exist before the traces are written.**
 * `AnnotationQueueRoutingListener.buffer` drops the `TracesCreated` event
 * outright unless `hasEnabledAutomation(workspace, project, TRACE)` already
 * answers true, and nothing re-submits a trace later on its own account. The
 * guard is cached, and the cache is evicted by the automation save itself
 * (`@CacheEvict` on `AnnotationQueueAutomationService.save`), so "create the
 * queue, then write the traces" is reliable while the reverse order is a race
 * against a 15-20s buffer window. A seeding fixture is the only place that
 * ordering can be stated once and held — a test that seeded its traces through
 * a fixture and then made its queue would have it backwards by construction.
 *
 * **Neither entity cascades.** Annotation queues survive `deleteProject`, and
 * `global-teardown.ts`'s run-prefix sweep knows nothing about traces at all, so
 * both are deleted explicitly here. A trailing cleanup step in the test would be
 * skipped by exactly the failures that leave the most behind.
 *
 * ## Why both traces go in ONE batch
 *
 * The negative half of the claim — the untagged trace is NOT routed — is
 * anchored on the positive one rather than on a timeout. A single
 * `POST /v1/private/traces/batch` puts both traces into the routing buffer in
 * the same instant, so they leave it in the same flush cycle; once the tagged
 * one is in the queue, the other has been through the same batch and been
 * rejected. There is no arbitrary wait to tune, and the spec never has to decide
 * how long "it did not arrive" should take.
 *
 * ## Why the premises are asserted here
 *
 * Both of them, before the browser or the spec sees anything:
 *
 *  - **the queue really stored the filter.** Everything downstream asserts what
 *    automation did with a `tags contains` filter. Over a queue that silently
 *    failed to store one, the tagged trace would never arrive and the exclusion
 *    assertion would pass for the wrong reason — a test that cannot fail,
 *    reading as coverage forever.
 *  - **the traces really carry the tags that discriminate them.** A batch whose
 *    `tags` were dropped produces two untagged traces, neither routed, and the
 *    spec would report a routing regression. Asserting the tags where a seeding
 *    failure names itself is what keeps that from being misread.
 */

/** How long a trace may take to become readable with its tags after the batch's 204. */
const TRACE_VISIBLE_TIMEOUT_MS = 60_000;

export const test = baseTest.extend<AutomationTagRoutedTracesFixtures>({
  automationTagRoutedTraces: async (
    { backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const queueId = uuid7();
    const queueName = `${testNamespace}-tag-routed-queue`;
    // Namespaced so the filter names a tag no other run could write, and so
    // nothing already in this workspace can satisfy it by accident.
    const routedTag = `${testNamespace}-routeme`;
    const otherTag = `${testNamespace}-other`;
    const matchingTraceId = uuid7();
    const nonMatchingTraceId = uuid7();
    const traceIds = [matchingTraceId, nonMatchingTraceId];

    try {
      const created = await backendClient.createAnnotationQueue({
        id: queueId,
        projectId: project.id,
        name: queueName,
        scope: 'trace',
        automation: {
          enabled: true,
          filterGroups: [[{ field: 'tags', operator: 'contains', value: routedTag }]],
        },
      });
      if (created.status !== 201) {
        throw new Error(
          `automationTagRoutedTraces fixture: creating queue ${queueName} answered ` +
            `${created.status}: ${created.message}`,
        );
      }

      // Premise one, established before a single trace exists — see the header.
      // The WHOLE automation block, not a lookup inside it: a queue that also
      // stored a group nobody configured would route traces this spec never
      // seeded, and a `filterGroups[0]` check would pass over it.
      const storedAutomation = await backendClient.getAnnotationQueueFilterAutomation(queueId);
      expect(
        storedAutomation,
        'the seeded queue must read back with an automation block',
      ).not.toBeNull();
      expect(storedAutomation, 'the queue stored the tags filter it was created with').toEqual({
        enabled: true,
        maxItemsInQueue: null,
        filterGroups: [[{ field: 'tags', operator: 'contains', value: routedTag }]],
      });

      // One request, deliberately — see the header on why the exclusion is a
      // contract rather than a race.
      const now = new Date();
      await backendClient.createTracesBatch({
        projectName: project.name,
        traces: [
          {
            id: matchingTraceId,
            name: `${testNamespace}-matching`,
            input: { question: `${testNamespace}-matching-in` },
            output: { answer: `${testNamespace}-matching-out` },
            tags: [routedTag],
            startTime: now,
            endTime: now,
          },
          {
            id: nonMatchingTraceId,
            name: `${testNamespace}-non-matching`,
            input: { question: `${testNamespace}-non-matching-in` },
            output: { answer: `${testNamespace}-non-matching-out` },
            tags: [otherTag],
            startTime: now,
            endTime: now,
          },
        ],
      });

      // Premise two. Polled because the batch write is eventually consistent,
      // and compared as whole tag lists so a trace that landed with the OTHER
      // trace's tag — which would make both assertions downstream meaningless —
      // fails here instead.
      for (const [id, tag, role] of [
        [matchingTraceId, routedTag, 'the trace the filter names'],
        [nonMatchingTraceId, otherTag, 'its batch-mate, which the filter does not name'],
      ] as const) {
        await expect
          .poll(async () => (await backendClient.getTracePayload(id))?.tags ?? null, {
            message: `${role} must be readable carrying exactly ['${tag}']`,
            timeout: TRACE_VISIBLE_TIMEOUT_MS,
            intervals: [500, 1_000, 2_000],
          })
          .toEqual([tag]);
      }

      const ref: AutomationTagRoutedTracesRef = {
        projectId: project.id,
        projectName: project.name,
        queueId,
        queueName,
        routedTag,
        otherTag,
        matchingTraceId,
        nonMatchingTraceId,
      };
      await testInfo.attach('opik.automationTagRoutedTraces', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        // Swallow-and-warn, never rethrow: a delete that failed here would
        // replace whichever seeding or assertion error actually broke the test.
        try {
          await backendClient.deleteAnnotationQueue(queueId);
        } catch (err) {
          console.warn(
            `[automationTagRoutedTraces fixture] queue delete warning for ${queueName}:`,
            err,
          );
        }
        try {
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[automationTagRoutedTraces fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './missing-trace-spans.fixture';
