import { test, expect } from '@e2e/fixtures';
import { AnnotationQueuePage } from '@e2e/pom/annotation-queue.page';

/**
 * Queue automation routing on a NON-SCORE trace filter — the half of
 * `automated-queue-fill` that opik#9831 (OPIK-8842) opened up.
 *
 * Before that change an automation could only match thresholds on named
 * feedback scores; it now matches any of the Logs trace and thread filters,
 * stored as OR-ed groups of AND-ed filters in `automation_rules.filters`.
 *
 * **Nothing in the estate reached this path.**
 * `annotation-queue-automated-fill.spec.ts` builds its queue out of score
 * conditions alone, and before #9831 the e2e backend client could not even
 * express anything else — `getAnnotationQueueAutomation` throws on any filter
 * whose field is not `feedback_scores`. So "a `tags contains` filter routes a
 * trace in" was asserted nowhere, and a build that evaluated only score filters
 * would leave every existing annotation-queue spec green.
 *
 * It is also a genuinely different code path, not a second case of the same one.
 * A score filter is satisfied by a `FeedbackScoresCreated` event carrying the
 * score; a `tags` filter is satisfied by the trace itself, on
 * `TracesCreated`, with no score ever written — which means the routing
 * consumer has to search the trace store rather than read scores it was handed.
 *
 * ## Why both surfaces
 *
 * The membership and the `automated` source are server-side facts, and they are
 * asserted as such. The Source column is asserted too, for the reason the
 * score-filter fill spec gives: `QueueItemSourceCell` renders NOTHING while its
 * membership lookup is in flight and stays empty if it fails, so an API-only
 * assertion would pass over a column that shows blank for every row — and the
 * pill is what a reviewer actually reads to tell an auto-routed item from one a
 * colleague added by hand.
 *
 * ## Why there is no wait to tune
 *
 * The exclusion is anchored on the match, not on a timeout. Both traces are
 * written in one `POST /v1/private/traces/batch`, so they enter the routing
 * buffer in the same instant and leave it in the same flush cycle; once the
 * tagged trace is in the queue, its batch-mate has been through the same batch
 * and been rejected. See the `automationTagRoutedTraces` fixture, which also
 * establishes — before anything can route — that the queue really stored the
 * filter and that each trace really carries the tag that discriminates it.
 */

/**
 * An item is routed between `debounceDelay` (15s) and `debounceDelay +
 * jobInterval` (20s) after the event that submitted it, per
 * `annotationQueueRouting` in config.yml; measured at ~18s on a local build.
 * The budget is several times that so a loaded CI box queueing the flush job
 * behind other work reads as slow, not as broken.
 */
const ROUTING_TIMEOUT_MS = 120_000;

test.describe(
  'Annotation queues — automated fill on a non-score filter',
  { tag: ['@t2-cuj', '@area:annotation-queues'] },
  () => {
    test(
      'a tags filter routes its trace in as automated and keeps its batch-mate out',
      { tag: ['@cap:annotation-queues.automated-queue-fill'] },
      async ({ automationTagRoutedTraces, backendClient, page }) => {
        const { queueId, projectId, matchingTraceId, nonMatchingTraceId } =
          automationTagRoutedTraces;

        await test.step('Automation routes the tagged trace in, and only it', async () => {
          // The lookup is asked about BOTH ids every poll, and the assertion
          // compares the whole answer. Searching for the tagged id alone — or
          // finding it inside a longer response — would pass just as well on a
          // build that routed every trace in the project regardless of the
          // filter, which is the regression this exists to catch.
          await expect
            .poll(
              async () =>
                (
                  await backendClient.searchAnnotationQueueItems(queueId, [
                    matchingTraceId,
                    nonMatchingTraceId,
                  ])
                ).items.length,
              {
                message:
                  'the trace carrying the tag the filter names should be routed into the queue ' +
                  'once the routing buffer has flushed',
                timeout: ROUTING_TIMEOUT_MS,
              },
            )
            .toBe(1);

          const { status, message, items } = await backendClient.searchAnnotationQueueItems(
            queueId,
            [matchingTraceId, nonMatchingTraceId],
          );
          expect(status, `the membership lookup answered: ${message}`).toBe(200);
          // `source` is the second half of the claim, not decoration: a trace
          // the routing consumer had never seen could still reach the queue as
          // a MANUAL add, and nothing about its membership would say so.
          expect(items).toEqual([{ id: matchingTraceId, source: 'automated' }]);
        });

        await test.step('And the queue holds exactly that one item', async () => {
          // Separate from the lookup above: that one only reports on the two ids
          // it was asked about, so a queue that had also swept in traces from
          // elsewhere in the project would satisfy it.
          const queue = await backendClient.getAnnotationQueue(queueId);
          expect(queue, 'the queue must still be readable').not.toBeNull();
          expect(queue!.itemsCount).toBe(1);
        });

        await test.step('The items tab shows the routed trace as Automated, and no row for the other', async () => {
          const queuePage = new AnnotationQueuePage(page);
          await queuePage.goto(projectId, queueId);
          await queuePage.waitForItemsReady();

          // Exactly one element, not `.first()`: an ambiguous match should fail
          // loudly rather than quietly assert against whichever row came back.
          await expect(queuePage.itemRow(matchingTraceId)).toHaveCount(1);
          const sourceCell = queuePage.itemSourceCell(matchingTraceId);
          await expect(sourceCell).toHaveCount(1);
          // Anchored and exact. The pill's own text is the claim — an empty cell
          // means the membership lookup never resolved, and a substring match
          // would also accept copy that said the opposite.
          await expect(sourceCell).toHaveText(/^\s*Automated\s*$/);

          await expect(
            queuePage.itemRow(nonMatchingTraceId),
            'the batch-mate the filter does not name has no row in the queue',
          ).toHaveCount(0);
        });
      },
    );
  },
);
