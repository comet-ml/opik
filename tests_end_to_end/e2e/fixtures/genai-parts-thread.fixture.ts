import { expect } from '@playwright/test';
import { test as baseTest } from './genai-preview-fallback-traces.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7 } from '../core/backend';
import type { ProjectRef } from '../core/backend';

/** How long the `trace_threads` aggregation may take to catch up with the traces. */
const THREADS_VISIBLE_TIMEOUT_MS = 180_000;

/**
 * The four markers the thread's two turns carry.
 *
 * `firstTurnInput` is what the Threads table's "First message" cell must
 * preview and `lastTurnOutput` what its "Last message" cell must preview. The
 * other two are the halves neither cell may pick: the first turn's OUTPUT and
 * the last turn's INPUT. Distinct tokens, so a cell that read the wrong end of
 * the conversation names which end it read.
 */
export const GENAI_THREAD_MARKERS = {
  firstTurnInput: 'THREAD-T1-IN-CONTENT',
  firstTurnOutput: 'THREAD-T1-OUT-CONTENT',
  lastTurnInput: 'THREAD-T2-IN-PARTS',
  lastTurnOutput: 'THREAD-T2-OUT-PARTS',
} as const;

export interface GenAIPartsThreadRef {
  project: ProjectRef;
  threadId: string;
  /** The `content`-shape turn, logged first. */
  firstTurnTraceId: string;
  /** The `parts`-shape turn, logged last. */
  lastTurnTraceId: string;
  /** 2 per turn — the Threads view counts an input and an output message each. */
  expectedMessageCount: number;
}

export interface GenAIPartsThreadFixtures {
  genaiPartsThread: GenAIPartsThreadRef;
}

/**
 * A two-turn conversation whose first turn is the OpenAI `content` shape and
 * whose last turn is the OTel GenAI `parts` shape.
 *
 * The Threads table's first/last-message cells run the same shared
 * `prettifyMessage` the Logs Input/Output cells do (both columns are
 * `PrettyCell`), and opik#9935 changed it. One thread spanning both shapes is
 * what makes the two cells assert different code paths in one row: the "First
 * message" cell has to preview a `content` message and the "Last message" cell
 * a `parts` one, so a change that broke either shape shows up as one cell
 * falling back to raw JSON next to a sibling that did not.
 *
 * Turns are spaced 4 seconds apart with explicit start/end times rather than
 * seeded with a sleep between them, so which turn is first is a property of the
 * payload and not of how fast the runner was.
 *
 * The thread aggregation is polled before `use()`: a thread row is materialised
 * from the traces that share its `thread_id` on a separate eventually-consistent
 * path, so a spec that opened the Threads tab without this would be timing the
 * aggregation rather than asserting the preview.
 */
export const test = baseTest.extend<GenAIPartsThreadFixtures>({
  genaiPartsThread: async ({ project, backendClient, testNamespace }, use, testInfo) => {
    const threadId = `${testNamespace}-genai-thread`;
    const firstTurnTraceId = uuid7();
    const lastTurnTraceId = uuid7();
    const base = new Date();

    try {
      await backendClient.createTracesBatch({
        projectName: project.name,
        traces: [
          {
            id: firstTurnTraceId,
            name: `${threadId}-turn-1`,
            threadId,
            startTime: base,
            endTime: new Date(base.getTime() + 1_500),
            input: {
              messages: [{ role: 'user', content: GENAI_THREAD_MARKERS.firstTurnInput }],
            },
            output: {
              choices: [
                {
                  index: 0,
                  message: { role: 'assistant', content: GENAI_THREAD_MARKERS.firstTurnOutput },
                },
              ],
            },
          },
          {
            id: lastTurnTraceId,
            name: `${threadId}-turn-2`,
            threadId,
            startTime: new Date(base.getTime() + 4_000),
            endTime: new Date(base.getTime() + 5_500),
            input: {
              messages: [
                {
                  role: 'user',
                  parts: [{ type: 'text', content: GENAI_THREAD_MARKERS.lastTurnInput }],
                },
              ],
            },
            output: {
              messages: [
                {
                  role: 'assistant',
                  parts: [{ type: 'text', content: GENAI_THREAD_MARKERS.lastTurnOutput }],
                },
              ],
            },
          },
        ],
      });

      const ref: GenAIPartsThreadRef = {
        project,
        threadId,
        firstTurnTraceId,
        lastTurnTraceId,
        expectedMessageCount: 4,
      };

      // Polled on the thread's own message count, not merely on the row
      // existing: a row that has aggregated one of its two turns would make the
      // "Last message" assertion below fail as though the parts shape did not
      // preview, which is the opposite of what such a failure would mean.
      await expect
        .poll(
          async () => {
            const answer = await backendClient.listThreads({
              projectId: project.id,
              size: 10,
            });
            return answer.threads.find((row) => row.id === threadId)?.numberOfMessages ?? null;
          },
          {
            message: `thread ${threadId} must have aggregated both of its turns`,
            timeout: THREADS_VISIBLE_TIMEOUT_MS,
            intervals: [2_000, 2_000, 5_000],
          },
        )
        .toBe(ref.expectedMessageCount);

      await testInfo.attach('opik.genaiPartsThread', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        try {
          // The thread itself is derived from these two traces and goes with
          // them; `deleteProject` would leave both behind.
          await backendClient.deleteTraces([firstTurnTraceId, lastTurnTraceId]);
        } catch (err) {
          console.warn('[genaiPartsThread fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './genai-preview-fallback-traces.fixture';
