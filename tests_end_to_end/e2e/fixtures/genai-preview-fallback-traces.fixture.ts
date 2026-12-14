import { expect } from '@playwright/test';
import { test as baseTest } from './genai-parts-traces.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { ProjectRef } from '../core/backend';

/**
 * The trailing user message's untyped part text, for the one row whose panel
 * the spec opens.
 *
 * Gemini-style: a part object with a `text` and no `type`. The frontend's own
 * mapper has a dedicated branch for exactly this shape, so it is a payload that
 * really occurs and not a contrived one.
 */
export const UNTYPED_PART_TEXT = 'PREVIEW-UNTYPED-GEMINI-PART';

/**
 * One row of the preview-fallback seed.
 *
 * `earlier` is the content of the FIRST user message — the one every row has in
 * common and the one the Input preview is expected to fall back to. It is
 * distinct per row on purpose: a cell that rendered the right string but for
 * the wrong row passes a shared marker and fails this.
 */
export interface PreviewFallbackRowRef {
  id: string;
  name: string;
  earlier: string;
}

export interface GenAIPreviewFallbackRef {
  project: ProjectRef;
  /** Trailing `role: "user"` message whose `parts` are Gemini-style untyped. */
  untypedParts: PreviewFallbackRowRef;
  /** Trailing `role: "user"` message whose `parts` is an empty array. */
  emptyParts: PreviewFallbackRowRef;
  /** Trailing `role: "user"` message whose `parts` is not an array at all. */
  nonArrayParts: PreviewFallbackRowRef;
  /**
   * The role control: the same unpreviewable trailing message, as `assistant`.
   *
   * This is what makes the three rows above a statement about the user-message
   * filter rather than about the payload. If this row's Input preview were
   * broken too, the cause would be the payload shape generally; it previewing
   * correctly localises the behaviour to `role === "user"` plus a `parts` key.
   */
  roleSwapped: PreviewFallbackRowRef;
  /**
   * The baseline control: the earlier message on its own.
   *
   * Proves the earlier message IS previewable in the first place, so a failure
   * above cannot be read as "this payload never previewed".
   */
  contentOnly: PreviewFallbackRowRef;
}

export interface GenAIPreviewFallbackFixtures {
  genaiPreviewFallback: GenAIPreviewFallbackRef;
}

/** A trailing message's `parts`, by row. */
const TRAILING_PARTS: Record<string, unknown> = {
  untypedParts: [{ text: UNTYPED_PART_TEXT }],
  emptyParts: [],
  nonArrayParts: 'not-a-list',
};

/**
 * Traces that mix the OpenAI `content` shape and the GenAI `parts` shape inside
 * ONE `messages` array.
 *
 * opik#9935 widened `prettifyOpenAIMessageLogic`'s user-message filter from
 * `"content" in m` to `("content" in m || "parts" in m)`. That function is
 * shared: it feeds the Logs Input/Output preview cells and the Threads
 * first/last-message cells on every row of the table everyone reads daily. A
 * trailing user message carrying a `parts` key the GenAI reader can produce no
 * preview from now wins `last(userMessages)` and the function returns
 * `undefined`, so the cell gives up and renders the whole payload as JSON
 * instead of falling back to the earlier message that previews perfectly well.
 *
 * Three payloads reproduce it and two controls localise it — see the field
 * comments. All five are seeded in one batch so they land in one project in one
 * write, and all five are read back through the API before the browser opens,
 * so a UI assertion cannot pass or fail on a seed that never arrived.
 *
 * Deterministic: no model call, no clock dependency, and every assertion is on
 * a literal marker. Traces are deleted explicitly, since `deleteProject` does
 * not cascade to them.
 */
export const test = baseTest.extend<GenAIPreviewFallbackFixtures>({
  genaiPreviewFallback: async ({ project, backendClient, testNamespace }, use, testInfo) => {
    const row = (key: string): PreviewFallbackRowRef => ({
      id: uuid7(),
      name: `${testNamespace}-preview-${key}`,
      earlier: `PREVIEW-EARLIER-${key.toUpperCase()}`,
    });

    const untypedParts = row('untypedParts');
    const emptyParts = row('emptyParts');
    const nonArrayParts = row('nonArrayParts');
    const roleSwapped = row('roleSwapped');
    const contentOnly = row('contentOnly');
    const all = [untypedParts, emptyParts, nonArrayParts, roleSwapped, contentOnly];

    try {
      await backendClient.createTracesBatch({
        projectName: project.name,
        traces: [
          ...(['untypedParts', 'emptyParts', 'nonArrayParts'] as const).map((key) => {
            const ref = { untypedParts, emptyParts, nonArrayParts }[key];
            return {
              id: ref.id,
              name: ref.name,
              input: {
                messages: [
                  { role: 'user', content: ref.earlier },
                  { role: 'user', parts: TRAILING_PARTS[key] },
                ],
              },
              // A plain `choices` output on every row, so the Output cell is a
              // positive control that the row previews at all: an Input cell
              // showing raw JSON next to an Output cell showing one line rules
              // out "this row did not render".
              output: {
                choices: [
                  { index: 0, message: { role: 'assistant', content: `${ref.earlier}-REPLY` } },
                ],
              },
            };
          }),
          {
            id: roleSwapped.id,
            name: roleSwapped.name,
            input: {
              messages: [
                { role: 'user', content: roleSwapped.earlier },
                { role: 'assistant', parts: [{ text: UNTYPED_PART_TEXT }] },
              ],
            },
            output: {
              choices: [
                {
                  index: 0,
                  message: { role: 'assistant', content: `${roleSwapped.earlier}-REPLY` },
                },
              ],
            },
          },
          {
            id: contentOnly.id,
            name: contentOnly.name,
            input: { messages: [{ role: 'user', content: contentOnly.earlier }] },
            output: {
              choices: [
                {
                  index: 0,
                  message: { role: 'assistant', content: `${contentOnly.earlier}-REPLY` },
                },
              ],
            },
          },
        ],
      });

      for (const ref of all) {
        await expect
          .poll(async () => (await backendClient.getTracePayload(ref.id))?.name ?? null, {
            message: `the ${ref.name} trace is readable by id`,
            timeout: 120_000,
            intervals: [1_000, 2_000, 5_000],
          })
          .toBe(ref.name);

        const payload = await backendClient.getTracePayload(ref.id);
        expect(payload, `the ${ref.name} trace came back`).not.toBeNull();
        const input = payload!.input as {
          messages?: Array<{ role?: string; content?: unknown }>;
        } | null;
        // The earlier message is the one every assertion in the spec falls back
        // to, so its survival is the precondition for all of them.
        expect(
          input?.messages?.[0],
          `${ref.name} kept its earlier user message verbatim`,
        ).toEqual({ role: 'user', content: ref.earlier });
      }

      const ref: GenAIPreviewFallbackRef = {
        project,
        untypedParts,
        emptyParts,
        nonArrayParts,
        roleSwapped,
        contentOnly,
      };
      await testInfo.attach('opik.genaiPreviewFallback', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces(all.map((r) => r.id));
        } catch (err) {
          console.warn('[genaiPreviewFallback fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './genai-parts-traces.fixture';
