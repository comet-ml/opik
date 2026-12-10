import { test, expect, GENAI_THREAD_MARKERS } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * The Threads table's first/last-message cells preview a conversation whose
 * turns mix the OpenAI `content` shape and the OTel GenAI `parts` shape
 * (opik#9935 / OPIK-9164).
 *
 * Both columns are the shared `PrettyCell` over the shared `prettifyMessage`,
 * the same pair the Logs Input/Output cells use and the function 9935 changed —
 * so a preview regression lands on the Threads tab as readily as on the Traces
 * tab, and no spec in the estate asserted either cell against a `parts` payload.
 * The nearest, `thread-search-multi-turn-aggregate.spec.ts`, reads these cells
 * but compares them only to THEMSELVES before and after a search, so a global
 * preview change passes it unchanged.
 *
 * One thread spanning both shapes is what makes the two cells assert different
 * code paths in one row: "First message" previews a `content` message through
 * the `content` branch, "Last message" previews a `parts` message through
 * `getGenAIPartsPreview`. A build that broke either shows one cell falling back
 * to raw JSON beside a sibling that did not.
 *
 * Its own file because the tag grammar allows a spec exactly one `@area:`, and
 * the Threads table's capabilities live under `threads`.
 *
 * Deterministic: both turns are written over `POST /v1/private/traces/batch`
 * with explicit start times 4 seconds apart, so which turn is first is a
 * property of the payload rather than of the runner's speed, and the fixture
 * waits for the thread to have aggregated both turns before the browser opens.
 */
test.describe(
  'Threads — previews across mixed message shapes',
  { tag: ['@t2-cuj', '@area:threads'] },
  () => {
    test(
      'the first and last message cells preview a content-shape turn and a parts-shape turn',
      { tag: ['@cap:threads.list-threads'] },
      async ({ genaiPartsThread, page }) => {
        const logs = new LogsPage(page);
        const { threadId } = genaiPartsThread;

        await test.step('Open the project Logs (Threads) table', async () => {
          await logs.gotoThreads(genaiPartsThread.project.id);
          await logs.waitForThreadsReady(threadId, { timeout: 90_000 });
          await expect(logs.threadsTab, 'the Threads tab is the active one').toBeChecked();
          await expect(logs.threadRow(threadId), 'exactly one row for this thread').toHaveCount(1);
        });

        await test.step('The row aggregated both turns', async () => {
          // Asserted in the browser too, not only in the fixture's API poll: a
          // row that listed one turn would preview the FIRST turn's output as
          // its last message, which is a wrong-but-plausible answer that the two
          // assertions below would otherwise have to carry on their own.
          expect(
            await logs.readThreadMessageCount(threadId),
            'two turns contribute four messages',
          ).toBe(genaiPartsThread.expectedMessageCount);
        });

        await test.step('First message is the content-shape turn’s input', async () => {
          // `toHaveText`, not `toContainText`: an unprettified payload renders as
          // the whole thing re-serialised as indented JSON, which contains every
          // marker in the turn — so only the exact string separates a working
          // preview from the fallback.
          await expect(
            logs.threadFirstMessageCell(threadId),
            "the first message previews the first turn's user content",
          ).toHaveText(GENAI_THREAD_MARKERS.firstTurnInput);
        });

        await test.step('Last message is the parts-shape turn’s output', async () => {
          await expect(
            logs.threadLastMessageCell(threadId),
            "the last message previews the last turn's assistant text part",
          ).toHaveText(GENAI_THREAD_MARKERS.lastTurnOutput);
        });
      },
    );
  },
);
