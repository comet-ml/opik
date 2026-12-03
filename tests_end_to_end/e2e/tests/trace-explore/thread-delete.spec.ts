import { test, expect } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import { ThreadPanelPage } from '@e2e/pom/thread-panel.page';
import type { BackendClient } from '@e2e/core/backend';
import type { DeletableThreadRef } from '@e2e/fixtures';

/** The window the Threads tab is read over, stated rather than inherited. */
const TIME_RANGE = 'past24hours';
/** Big enough that the whole seed is on one page, so a row count is the answer. */
const PAGE_SIZE = 25;

/** How long a thread delete may take to settle in the two API reads. */
const SETTLE = { timeout: 60_000, intervals: [500, 1_000, 2_000] };

/**
 * The project's threads and traces, as the two independently-written reads
 * behind the Threads table and the Traces table answer them.
 *
 * Both halves together, and both as `{ total, ids }` rather than ids alone,
 * because a delete can fail in more ways than "the row is still there":
 *
 *  - it can remove the thread row and ORPHAN the traces, which the threads
 *    read alone cannot see (the Threads table shows no trace), and
 *  - it can return the right rows beside a `total` that still counts the
 *    deleted ones — the listing and the count are separate queries.
 */
async function readProject(
  backendClient: BackendClient,
  projectId: string,
): Promise<{
  threads: { total: number; ids: string[] };
  traces: { total: number; ids: string[] };
}> {
  const [threadPage, tracePage] = await Promise.all([
    backendClient.listThreads({ projectId, size: 100 }),
    backendClient.listTracePage({ projectId, size: 100 }),
  ]);
  return {
    threads: { total: threadPage.total, ids: threadPage.threads.map((t) => t.id).sort() },
    traces: { total: tracePage.total, ids: [...tracePage.ids].sort() },
  };
}

const sorted = (values: string[]): string[] => [...values].sort();

/** Every trace id of the given threads, sorted — the population they account for. */
const tracesOf = (...threads: DeletableThreadRef[]): string[] =>
  sorted(threads.flatMap((thread) => thread.traceIds));

/**
 * Poll until the project holds exactly these threads and exactly their traces.
 *
 * Polled because the delete is answered before it has propagated to both
 * reads, and asserted as the WHOLE answer because that is the claim: a thread
 * delete is scoped to the ids it was given, so every other thread — and every
 * other thread's traces — must still be there afterwards. Comparing only the
 * deleted ids against "not found" would pass equally well for a delete that
 * took the project.
 */
async function expectProjectHolds(
  backendClient: BackendClient,
  projectId: string,
  expected: DeletableThreadRef[],
  label: string,
): Promise<void> {
  const traceIds = tracesOf(...expected);
  // Guards the expectation itself: the `total` below is derived from the thread
  // count and the id list from the fixture's refs, so a fixture that changed
  // its turns-per-thread would otherwise make the poll unsatisfiable and
  // surface as a product failure.
  expect(
    traceIds.length,
    `${label}: the expected trace population is two per thread`,
  ).toBe(expected.length * 2);

  await expect.poll(() => readProject(backendClient, projectId), SETTLE).toEqual({
    threads: { total: expected.length, ids: sorted(expected.map((t) => t.threadId)) },
    traces: { total: expected.length * 2, ids: traceIds },
  });
}

/**
 * Thread delete — the control opik#9920 added, on both of the surfaces it added
 * it to, and the cascade neither of them shows.
 *
 * `threads.thread-actions-panel` was the one uncovered capability in this area
 * and nothing in the estate deleted a thread at all: every `thread` delete in
 * it is fixture teardown, where nothing reads the result. The nearest guard,
 * `workspace-role-trace-checks.ts`, is an API-level `checkTraceDelete` on
 * TRACES, and its only UI-visibility check is the Annotate button.
 *
 * Two tests, one per control, because 9920 renders them from two separate
 * `canDeleteTraces` branches with two separate `ConfirmDialog`s — the actions
 * panel's is titled "Delete threads", the details panel's "Delete thread" —
 * and either can break while the other works.
 *
 * The specific worry the release's manual list raises is that a conditionally
 * mounted dialog leaves a DEAD BUTTON for a user who can delete: the control
 * renders, the click does nothing. So each test asserts the whole chain rather
 * than just the end state — the button is there and enabled, the dialog opens
 * and carries its warning, the call answers 204, the row leaves the table with
 * no reload, and the server agrees. A build whose dialog never mounted would
 * pass an end-state-only assertion on the API and still be the reported bug.
 *
 * Driven through the UI and read back through the API because the cascade is
 * invisible to the surface that triggers it. The Threads table shows no trace,
 * so "deleting threads will also remove all linked traces" — the dialog's own
 * warning, and the irreversible half of the action — can only be checked
 * server-side. That is also where a delete that orphaned its traces instead of
 * cascading looks identical to a correct one from the browser.
 *
 * Deliberately NOT covered here: the other half of 9920, which is the control
 * being ABSENT for Read and Annotate. That needs a second account holding a
 * workspace role, which no fixture in this estate can mint without driving
 * Configuration → Members, and `OPIK_PERM_USER_EMAIL` is unset on the
 * environments this runs against — so the estate's own `workspace-roles` suite
 * hard-skips there too. What is asserted is the permitted-role half: a user who
 * can delete is not wrongly blocked, and the delete scopes exactly.
 */
test.describe('Thread deletion', { tag: ['@t2-cuj', '@area:threads'] }, () => {
  // The budget has to cover the `deletableThreads` fixture, not just the body:
  // it writes eight traces and then waits for four `trace_threads` rows to
  // materialise and for each to own the right two traces, which is eventually
  // consistent and polled for up to 120s. `describe.configure` and not
  // `test.setTimeout`, which is called from the body and so comes too late to
  // cover fixture setup.
  test.describe.configure({ timeout: 300_000 });

  test(
    "the threads actions panel's trash deletes exactly the ticked threads and cascades their traces",
    { tag: ['@cap:threads.thread-actions-panel'] },
    async ({ deletableThreads, backendClient, page }) => {
      const { bulk, panel, bystander, all, projectId } = deletableThreads;
      const [doomedA, doomedB] = bulk;
      const logs = new LogsPage(page);

      await test.step('The seed really holds before anything is deleted', async () => {
        // Every assertion after the delete is an absence, and an absence over a
        // seed that never landed cannot fail. The fixture already waited for
        // this shape; stating it here is what makes the later numbers readable
        // as a change rather than as a coincidence.
        await expectProjectHolds(backendClient, projectId, all, 'seed');
      });

      await test.step('Open the Threads tab: all four conversations are listed', async () => {
        await logs.gotoThreads(projectId, { timeRange: TIME_RANGE, size: PAGE_SIZE });
        await logs.waitForThreadsReady(bystander.threadId, { timeout: 60_000 });
        expect(await logs.activeLogsTab(), 'the Threads tab is the active one').toBe('threads');
        await expect(logs.threadRows).toHaveCount(all.length);
        expect(sorted(await logs.readThreadIdsOnPage()), 'exactly the seeded threads').toEqual(
          sorted(all.map((t) => t.threadId)),
        );
      });

      await test.step('With nothing ticked, the actions panel is not on screen at all', async () => {
        // `ThreadsTab` renders `SelectionActionBar` only while a row is
        // selected, so this is the baseline that makes the next step's
        // `toHaveCount(1)` mean "the panel appeared" rather than "something
        // trash-shaped was already there".
        await expect(logs.threadsBulkDeleteButton).toHaveCount(0);
      });

      await test.step('Tick two threads: the trash button appears, enabled', async () => {
        await logs.selectThread(doomedA.threadId);
        await logs.selectThread(doomedB.threadId);
        await expect(logs.selectionCount(2), 'the bar reports two selected').toBeVisible();
        // Exactly one, so the locator cannot be resolving to some other trash
        // icon on the page — which is what makes it safe to click unscoped.
        await expect(logs.threadsBulkDeleteButton).toHaveCount(1);
        await expect(logs.threadsBulkDeleteButton).toBeVisible();
        await expect(
          logs.threadsBulkDeleteButton,
          'a user who can delete gets a live button, not a dead one',
        ).toBeEnabled();
      });

      const status = await test.step('Its confirm dialog opens and carries the cascade warning', async () => {
        await logs.threadsBulkDeleteButton.click();
        const dialog = logs.deleteThreadsDialog;
        // The dialog is mounted conditionally on the same `canDeleteTraces` the
        // button is, and a wrong condition there is the reported failure mode:
        // the button clicks and nothing happens.
        await expect(dialog, "the panel's ConfirmDialog mounted").toBeVisible();
        await expect(
          dialog.getByText(LogsPage.DELETE_THREADS_DIALOG_DESCRIPTION, { exact: true }),
          'the only warning a user gets about the trace cascade',
        ).toBeVisible();
        return logs.confirmDeleteThreads();
      });

      await test.step('The batch-delete call succeeded', () => {
        // The endpoint opik#10001 put `TRACE_DELETE` on. A 403 here closes the
        // dialog exactly as a 204 does, so the status is the only place the two
        // are distinguishable from the browser.
        expect(status, 'POST /v1/private/traces/threads/delete').toBe(204);
      });

      await test.step('Exactly those two rows leave the table, with no reload', async () => {
        // No page.reload() on purpose: the table has to drop them on its own.
        await expect(logs.threadRow(doomedA.threadId)).toHaveCount(0);
        await expect(logs.threadRow(doomedB.threadId)).toHaveCount(0);
        await expect(logs.threadRow(panel.threadId)).toBeVisible();
        await expect(logs.threadRow(bystander.threadId)).toBeVisible();
        await expect(logs.threadRows).toHaveCount(2);
        expect(sorted(await logs.readThreadIdsOnPage()), 'exactly the two survivors').toEqual(
          sorted([panel.threadId, bystander.threadId]),
        );
      });

      await test.step('The server holds two threads and exactly their four traces', async () => {
        await expectProjectHolds(backendClient, projectId, [panel, bystander], 'after bulk delete');
      });

      await test.step('The deleted threads took their own traces and nothing else', async () => {
        // The per-id half of the same claim. The population assertion above
        // cannot distinguish a trace that was deleted from one the listing
        // simply stopped returning, and a by-id read can: `GET /traces/{id}`
        // is a different query from the listing.
        for (const traceId of [...doomedA.traceIds, ...doomedB.traceIds]) {
          expect(
            await backendClient.getTrace(traceId),
            `trace ${traceId} belonged to a deleted thread`,
          ).toBeNull();
        }
        // And the bystander in substance, not just in the id set: a cascade
        // that over-reached could have taken a surviving thread's turns while
        // leaving the aggregate row that renders in the table.
        expect(
          (
            await backendClient.listThreadTraces({ projectId, threadId: bystander.threadId })
          ).map((trace) => trace.id),
          'the untouched thread keeps both of its turns',
        ).toEqual(bystander.traceIds);
      });
    },
  );

  test(
    "the thread details panel's Delete removes the thread, its traces and the panel",
    { tag: ['@cap:threads.thread-actions-panel'] },
    async ({ deletableThreads, backendClient, page }) => {
      const { bulk, panel: doomed, bystander, all, projectId } = deletableThreads;
      const survivors = [bulk[0], bulk[1], bystander];
      const logs = new LogsPage(page);

      await test.step('The seed really holds before anything is deleted', async () => {
        await expectProjectHolds(backendClient, projectId, all, 'seed');
      });

      const threadPanel = await test.step('Open one conversation in its details panel', async () => {
        await logs.gotoThreads(projectId, { timeRange: TIME_RANGE, size: PAGE_SIZE });
        await logs.waitForThreadsReady(doomed.threadId, { timeout: 60_000 });
        await expect(logs.threadRows).toHaveCount(all.length);

        const opened = await logs.openThreadById(doomed.threadId);
        await opened.waitForFullyLoaded();
        // The panel is showing this conversation, not an empty shell: the
        // Actions menu belongs to whatever thread the panel loaded, so a panel
        // that opened on nothing would delete from a header alone.
        await expect(opened.turns, 'both turns of the conversation render').toHaveCount(
          doomed.traceIds.length,
        );
        return opened;
      });

      const status = await test.step('Its Actions menu offers Delete, and the confirm dialog mounts', async () => {
        await threadPanel.actionsMenuTrigger.click();
        await expect(
          threadPanel.deleteMenuItem,
          'a user who can delete sees the menu item',
        ).toBeVisible();
        await threadPanel.deleteMenuItem.click();

        const dialog = threadPanel.deleteThreadDialog;
        await expect(dialog, "the panel's own ConfirmDialog mounted").toBeVisible();
        await expect(
          dialog.getByText(ThreadPanelPage.DELETE_DIALOG_DESCRIPTION, { exact: true }),
          'the panel warns about the trace cascade too',
        ).toBeVisible();
        return threadPanel.confirmDeleteThread();
      });

      await test.step('The batch-delete call succeeded', () => {
        expect(status, 'POST /v1/private/traces/threads/delete').toBe(204);
      });

      await test.step('The panel closes and stops naming the thread it was showing', async () => {
        // `handleThreadDelete` calls `onClose()` before it fires the mutation,
        // and the `thread` param is how the panel is addressed — a panel that
        // closed visually while leaving the param set reopens on a thread that
        // no longer exists on the next render. See `waitForClosed` for why the
        // panel's root element is the wrong thing to assert on.
        await threadPanel.waitForClosed();
      });

      await test.step('Its row leaves the table with no reload, and the others stay', async () => {
        await expect(logs.threadRow(doomed.threadId)).toHaveCount(0);
        for (const survivor of survivors) {
          await expect(logs.threadRow(survivor.threadId)).toBeVisible();
        }
        await expect(logs.threadRows).toHaveCount(survivors.length);
        expect(sorted(await logs.readThreadIdsOnPage()), 'exactly the three survivors').toEqual(
          sorted(survivors.map((t) => t.threadId)),
        );
      });

      await test.step('The server holds three threads and exactly their six traces', async () => {
        await expectProjectHolds(backendClient, projectId, survivors, 'after panel delete');
      });

      await test.step('The deleted thread took its own traces and nothing else', async () => {
        for (const traceId of doomed.traceIds) {
          expect(
            await backendClient.getTrace(traceId),
            `trace ${traceId} belonged to the deleted thread`,
          ).toBeNull();
        }
        expect(
          (
            await backendClient.listThreadTraces({ projectId, threadId: bystander.threadId })
          ).map((trace) => trace.id),
          'the untouched thread keeps both of its turns',
        ).toEqual(bystander.traceIds);
      });
    },
  );
});
