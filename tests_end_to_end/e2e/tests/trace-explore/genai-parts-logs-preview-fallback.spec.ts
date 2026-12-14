import { test, expect, UNTYPED_PART_TEXT } from '@e2e/fixtures';
import type { PreviewFallbackRowRef } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * A trailing user message the GenAI reader cannot preview must not suppress the
 * Logs Input preview of the message before it (opik#9935 / OPIK-9164).
 *
 * This is the silent half of 9935. The PR widened the user-message filter in the
 * SHARED `prettifyOpenAIMessageLogic` (`apps/opik-frontend/src/lib/traces.ts`)
 * from `"content" in m` to `("content" in m || "parts" in m)`, so a
 * `parts`-carrying user message now wins `last(userMessages)`. When the GenAI
 * reader can produce no preview from those parts the function returns
 * `undefined` instead of falling back to the earlier message — and `PrettyCell`
 * answers an unprettified payload by rendering the whole thing as indented JSON.
 *
 * Why it is worth a permanent spec rather than a note:
 *
 * - The function is shared by the Logs Input/Output cells and the Threads
 *   first/last-message cells, i.e. every row of the route everyone reads daily.
 * - It has nothing to do with GenAI from the user's side. Any payload that mixes
 *   a `content` message and a `parts` message in one `messages` array is
 *   affected, and the frontend's own mapper has a dedicated branch for untyped
 *   Gemini-style parts, so such payloads are known to exist.
 * - The failure is silent and asymmetric: the Output cell beside it is correct,
 *   so nothing on screen says the Input cell gave up.
 *
 * The three reproducing payloads and the two controls are described on
 * `genai-preview-fallback-traces.fixture.ts`. Every assertion here is
 * `toHaveText` against one literal — the raw-JSON fallback CONTAINS the earlier
 * message's marker, so a `toContainText` assertion would pass over the defect.
 *
 * STATUS on 2.4.12 (staging): the control test below passes; the fallback test
 * is `test.fail()` with the three payloads reproducing. See the comment on it.
 *
 * Re-confirmed 2026-12-11 against a local stack built from this branch's head,
 * so it is the product and not staging's weather: the Input cell renders the
 * whole `{"messages":[…]}` payload as indented JSON where
 * `PREVIEW-EARLIER-UNTYPEDPARTS` belongs, while the Output cell of the same row
 * previews normally and the two control rows pass. The product question — restore
 * the fallback, or treat admitting `parts` without previewing them as intended —
 * is still open, and this spec states the 2.4.11 answer until it is decided.
 */

/** The exact text a correctly-previewing Input cell shows for a row. */
const expectedPreview = (row: PreviewFallbackRowRef): string => row.earlier;

test.describe(
  'Trace Explore — Logs preview fallback across mixed message shapes',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'an unpreviewable trailing message does not suppress an earlier user message in the Input cell',
      { tag: ['@cap:traces.list-traces'] },
      async ({ genaiPreviewFallback, page }) => {
        // QA: failing on staging for 2.4.12, and reproduced three ways.
        // `prettifyOpenAIMessageLogic` now admits a user message on its `parts`
        // key alone, so a trailing `role: "user"` message whose parts yield no
        // preview wins `last(userMessages)`, the function returns `undefined`,
        // and the Input cell renders the whole payload as raw JSON instead of
        // the earlier user message — which previews correctly on its own (the
        // `contentOnly` control) and when the same trailing message is an
        // `assistant` (the `roleSwapped` control), both asserted in the test
        // below. The product has not yet decided whether the fallback should be
        // restored or whether admitting `parts` without previewing them is
        // intended; the assertions here state the 2.4.11 behaviour, which is the
        // one a reader of the table expects.
        // Remove test.fail() once this passes; Playwright reports it when it does.
        test.fail();

        const logs = new LogsPage(page);
        const { untypedParts, emptyParts, nonArrayParts } = genaiPreviewFallback;

        await test.step('Open the project Logs (Traces) table', async () => {
          await logs.gotoTraces(genaiPreviewFallback.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          for (const row of [untypedParts, emptyParts, nonArrayParts]) {
            await logs.waitForTraceRow(row.id);
          }
        });

        for (const [shape, row] of [
          ['Gemini-style untyped parts', untypedParts],
          ['an empty parts array', emptyParts],
          ['a parts value that is not an array', nonArrayParts],
        ] as const) {
          await test.step(`The Input cell falls back to the earlier message for ${shape}`, async () => {
            await expect(
              logs.payloadPreviewCell(row.id, 'input'),
              'exactly one Input cell for this row',
            ).toHaveCount(1);
            await expect(
              logs.payloadPreviewCell(row.id, 'input'),
              `with ${shape} trailing, the Input preview is still the earlier user message`,
            ).toHaveText(expectedPreview(row));
            // The positive control inside the row: an Output cell that previews
            // normally rules out "this row rendered nothing", so a red Input
            // assertion can only be about the input preview.
            await expect(
              logs.payloadPreviewCell(row.id, 'output'),
              'the Output cell of the same row previews normally',
            ).toHaveText(`${row.earlier}-REPLY`);
          });
        }
      },
    );

    test(
      'the earlier user message previews on its own and when the trailing message is an assistant',
      { tag: ['@cap:traces.list-traces'] },
      async ({ genaiPreviewFallback, page }) => {
        const logs = new LogsPage(page);
        const { roleSwapped, contentOnly } = genaiPreviewFallback;

        await test.step('Open the project Logs (Traces) table', async () => {
          await logs.gotoTraces(genaiPreviewFallback.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          for (const row of [roleSwapped, contentOnly]) {
            await logs.waitForTraceRow(row.id);
          }
        });

        await test.step('A user message alone previews as its content', async () => {
          // The baseline. Without it, the failing test next door could be read
          // as "this payload never previewed", which would make it a note about
          // an unsupported shape rather than a regression in a supported one.
          await expect(
            logs.payloadPreviewCell(contentOnly.id, 'input'),
            'exactly one Input cell for this row',
          ).toHaveCount(1);
          await expect(
            logs.payloadPreviewCell(contentOnly.id, 'input'),
            'a lone user message previews as its own content',
          ).toHaveText(expectedPreview(contentOnly));
        });

        await test.step('The same trailing message as an assistant leaves the preview alone', async () => {
          // The discriminating control: identical payload, one word changed. It
          // is what makes the failure above a statement about the user-message
          // filter rather than about the payload shape in general.
          await expect(
            logs.payloadPreviewCell(roleSwapped.id, 'input'),
            'an unpreviewable ASSISTANT message does not take over the input preview',
          ).toHaveText(expectedPreview(roleSwapped));
        });
      },
    );

    test(
      'the trace panel renders both user turns of a payload whose preview gives up',
      { tag: ['@cap:traces.messages-tab'] },
      async ({ genaiPreviewFallback, page }) => {
        const logs = new LogsPage(page);
        const { untypedParts } = genaiPreviewFallback;

        const panel = await test.step('Open the untyped-parts trace', async () => {
          await logs.gotoTraces(genaiPreviewFallback.project.id);
          await logs.waitForReady({ timeout: 90_000 });
          const opened = await logs.openTraceById(untypedParts.id);
          await opened.waitForFullyLoaded();
          return opened;
        });

        await test.step('Both user turns render, each with its own text', async () => {
          // This is what pins the failing test above as a PREVIEW defect rather
          // than a data one: the same payload renders completely in the panel,
          // including the untyped part the one-line preview could make nothing
          // of. Without this assertion "the cell shows raw JSON" could equally
          // be read as the payload being unrenderable.
          await expect(
            panel.messagesTab,
            'the mixed-shape payload is still claimed as a conversation',
          ).toHaveAttribute('aria-selected', 'true');
          await expect(
            panel.messageBody('User'),
            'both user messages render as their own turns',
          ).toHaveCount(2);
          await expect(
            panel.messageMarkdown('User').first(),
            "the earlier turn renders the content the Input cell should have previewed",
          ).toHaveText(untypedParts.earlier);
          await expect(
            panel.messageMarkdown('User').last(),
            'the trailing turn renders its untyped part as text',
          ).toHaveText(UNTYPED_PART_TEXT);
        });
      },
    );
  },
);
