import type { Page } from '@playwright/test';
import { test, expect, SHARED_FILES, SPAN_A_ONLY_FILE } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { TracePanelPage } from '@e2e/pom/trace-panel.page';

/**
 * One `Attachment` list reused across a trace and two sibling spans (opik#10161,
 * issue 10160).
 *
 * `ObservationData._update_attachments` used to STORE the caller's list on the
 * first update and `extend()` it on every later one:
 *
 *     if self.attachments is None:
 *         self.attachments = attachments      # the CALLER's list
 *     else:
 *         self.attachments.extend(attachments)
 *
 * so ordinary code — build `files` once, attach it to a trace and to a couple of
 * spans — ended up with two defects at once. The caller's own list grew, and
 * because every observation handed it aliased the same object, a later update to
 * ONE of them appended files to all the others. An observation the user had
 * finished with silently gained a file from somewhere else.
 *
 * ## Why the estate could not have caught it
 *
 * The three attachment specs beside this one (`trace-attachments.spec.ts`,
 * `trace-attachment-media-preview.spec.ts`,
 * `trace-attachment-mime-classification.spec.ts`) all upload through the REST
 * presigned flow and read back with `backendClient.listAttachments` — none of
 * them goes anywhere near the SDK's merge, and nothing in `opik-sdk-driver`
 * passed `attachments` at all. The capability key reads covered; this path was
 * not. The fix shipped with one unit test
 * (`tests/unit/api_objects/span/test_span_data.py`).
 *
 * ## The arrangement, and why it is this one
 *
 * One shared list of two files, plus a THIRD file in a list of its own:
 *
 *  - the trace takes the shared list, once;
 *  - **span A** takes the shared list, then is updated again with the separate
 *    list — the second update is what reached the `extend()` branch;
 *  - **span B**, its sibling, takes the shared list once, after that.
 *
 * Order is load-bearing. The trace and span B are handed the list BEFORE span A
 * appends to it, so on the broken build both ship `span-a-only-gamma.txt`, a
 * file neither of them was ever given. Span A is the control: three files is the
 * right answer for it on the fixed build and on the broken one, so a build that
 * stopped merging altogether fails here rather than passing as a fix.
 *
 * Three independent consequences, each asserted:
 *
 *  1. **The caller's list did not grow** — in the bridge's own process, which is
 *     the only place it is visible.
 *  2. **No observation stored the caller's list.** Identity, not equality: a
 *     copy of the shared list compares equal to it, so only `is` distinguishes
 *     the two builds.
 *  3. **Each entity stored exactly its own files**, at the API and then in the
 *     trace panel — which is where a user would actually come across a file on
 *     an observation they never attached one to.
 *
 * Deterministic: no LLM, no wall clock, fixed file names and fixed bytes.
 *
 * NOTE on which SDK this drives. The bridge resolves `opik` from this checkout
 * (`[tool.uv.sources]` in its pyproject), not from the published wheel — the
 * estate's deliberate choice, since a released wheel cannot show a regression in
 * code that has not shipped. On this branch that is `main` with 2.4.9 merged in,
 * so the code under test is the fixed `_update_attachments`.
 */
test.describe(
  'Trace Explore — a reused SDK attachment list',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    /** Four observation writes plus one presigned upload per file, then a settling wait. */
    test.slow();

    test(
      "a reused attachment list is never mutated, and every observation keeps only its own files",
      { tag: ['@cap:traces.attachments-media'] },
      async ({ reusedAttachmentList }) => {
        await test.step("The caller's lists are exactly what the caller built", async () => {
          // The defect itself, read from inside the bridge's process. Pre-fix
          // the shared list came back three entries long, having been appended
          // to by a span update the caller never pointed at it.
          expect(
            reusedAttachmentList.callerSharedFileNames,
            'the reused list holds the two files it was built with, in order, after four updates',
          ).toEqual(SHARED_FILES.map((f) => f.fileName));
          // The control list. Handed over exactly once, so it has no reason to
          // change in either build — if THIS one moved, the comparison above is
          // measuring something other than the aliasing bug.
          expect(
            reusedAttachmentList.callerExtraFileNames,
            "span A's own list is untouched too",
          ).toEqual([SPAN_A_ONLY_FILE.fileName]);
        });

        await test.step("No observation holds the caller's list object", async () => {
          // Asserted over all three at once so a report names every observation
          // that aliased, rather than stopping at the first.
          expect(
            reusedAttachmentList.observations.map(
              (o) => `${o.name}=${o.inMemory.isCallerList}`,
            ),
            'each observation merged into a list of its own — storing the caller\'s is what ' +
              'let one observation\'s update reach all the others',
          ).toEqual(reusedAttachmentList.observations.map((o) => `${o.name}=false`));
        });

        await test.step('Each observation merged to exactly its own files in memory', async () => {
          // What the SDK was about to upload. Compared whole rather than
          // searched: "my files are in there" would pass for span B carrying a
          // third file as well, which IS the bug.
          expect(
            reusedAttachmentList.observations.map(
              (o) => `${o.name}=${[...o.inMemory.fileNames].sort().join(',')}`,
            ),
            'the trace and span B hold the two shared files; span A holds those plus its own',
          ).toEqual(
            reusedAttachmentList.observations.map(
              (o) => `${o.name}=${o.expectedFileNames.join(',')}`,
            ),
          );
        });

        await test.step('And the backend stored exactly those files against each entity', async () => {
          // The same claim one layer out, over `GET /v1/private/attachment/list`
          // per entity: the in-memory list is what the SDK meant to send, this
          // is what a reader of the trace actually finds.
          expect(
            reusedAttachmentList.observations.map(
              (o) => `${o.name}=${o.storedFileNames.join(',')}`,
            ),
            'no entity stored a file it was not given — and none lost one it was',
          ).toEqual(
            reusedAttachmentList.observations.map(
              (o) => `${o.name}=${o.expectedFileNames.join(',')}`,
            ),
          );
        });
      },
    );

    test(
      'the trace panel shows each observation only its own attachments',
      { tag: ['@cap:traces.attachments-media'] },
      async ({ reusedAttachmentList, page }) => {
        const logs = new LogsPage(page);
        const [traceObservation, spanA, spanB] = reusedAttachmentList.observations;

        const panel = await test.step('Open the trace', async () => {
          // Range and page size stated rather than inherited: both are persisted
          // per project, so an unstated one is whatever the browser profile last
          // held.
          await logs.gotoTraces(reusedAttachmentList.projectId, {
            timeRange: 'alltime',
            size: 100,
          });
          await logs.waitForReady();
          const opened = await logs.openTraceById(reusedAttachmentList.traceId);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('The trace itself renders only the two files it was given', async () => {
          // Details first: the viewer opens on Messages whenever the selected
          // observation's payload reads as a conversation, and Radix mounts only
          // the selected tab — so the Attachments block does not exist in the DOM
          // until this runs. See the POM method.
          await panel.openDetailsTab();
          await panel.openAttachments();
          // Present at all before anything is counted: the section renders
          // nothing for an observation with no media, so a zero count would
          // otherwise be satisfied by a panel that failed to load it.
          await expect(panel.attachmentsSection).toBeVisible();
          await expectOnlyFiles(panel, traceObservation.expectedFileNames);
          await expect(
            panel.attachmentThumbnail(SPAN_A_ONLY_FILE.fileName),
            `the trace must not render '${SPAN_A_ONLY_FILE.fileName}' — it was attached to a ` +
              'span, and the trace was handed its list before that happened',
          ).toHaveCount(0);
        });

        await test.step('The span tree lists both spans', async () => {
          // Waited for explicitly, and through the POM's retrying helper: the
          // tree comes from a separate, per-workspace rate-limited query, and a
          // shed answer is kept without refetching — so a click fired too early
          // reads as "the span is missing". See the POM method.
          await panel.waitForSpanTreeNodes([spanA.name, spanB.name]);
        });

        await test.step('Span A renders all three — the merge still merges', async () => {
          // The control, in the UI. Without it, "span B shows two files" would
          // also be satisfied by a build on which attachment merging had stopped
          // working altogether.
          await selectAndSettle(panel, page, spanA.name, spanA.entityId);
          await panel.openDetailsTab();
          await panel.openAttachments();
          await expectOnlyFiles(panel, spanA.expectedFileNames);
        });

        await test.step('Span B renders only the two it was given', async () => {
          await selectAndSettle(panel, page, spanB.name, spanB.entityId);
          await panel.openDetailsTab();
          await panel.openAttachments();
          await expectOnlyFiles(panel, spanB.expectedFileNames);
          await expect(
            panel.attachmentThumbnail(SPAN_A_ONLY_FILE.fileName),
            `span B must not render '${SPAN_A_ONLY_FILE.fileName}' — that file belongs to its ` +
              'sibling, and pre-opik#10161 it arrived here through the list they shared',
          ).toHaveCount(0);
        });
      },
    );
  },
);

/**
 * The panel is showing exactly `fileNames` as attachments, and nothing else.
 *
 * Both halves matter: one thumbnail per expected name is "mine are there", and
 * the total tile count is "and no others" — which is the assertion a leaked
 * attachment fails. A per-name check alone would pass over a panel that also
 * rendered a sibling's file.
 */
async function expectOnlyFiles(
  panel: TracePanelPage,
  fileNames: readonly string[],
): Promise<void> {
  await expect(
    panel.attachmentTiles,
    `the Attachments block holds exactly ${fileNames.length} tile(s): ${fileNames.join(', ')}`,
  ).toHaveCount(fileNames.length);
  for (const fileName of fileNames) {
    await expect(
      panel.attachmentThumbnail(fileName),
      `one thumbnail for ${fileName}`,
    ).toHaveCount(1);
    await expect(
      panel.attachmentLabel(fileName),
      `${fileName} is labelled in the panel`,
    ).toBeVisible();
  }
}

/**
 * Select a span in the tree and pin the viewer to it before anything is read.
 *
 * `selectSpan` only waits for SOME span to be in the URL, so without this a
 * click that left the viewer on the previously selected observation could
 * satisfy the next assertion with the previous entity's attachments. The counts
 * walked here differ at every step (2 → 3 → 2), so a stale render cannot match
 * the expected one — but only because the selection is pinned as well.
 */
async function selectAndSettle(
  panel: TracePanelPage,
  page: Page,
  spanName: string,
  spanId: string,
): Promise<void> {
  await panel.selectSpan(spanName);
  await expect
    .poll(() => new URL(page.url()).searchParams.get('span'), {
      message: `the panel must be showing '${spanName}' itself, not whichever observation was selected before it`,
    })
    .toBe(spanId);
}
