import { test as baseTest, expect } from './environment-split-thread.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type ProjectRef, type SpanBatchSeed } from '../core/backend';

/**
 * Six traces, 100–600ms apart, two of them errored, each with one priced LLM
 * span under it.
 *
 * Six *different* durations so p50 and p99 are genuinely two different
 * aggregates — six identical ones would also be what a p99 wired to the p50
 * query reported. Two errors rather than none so the Errors card reads a number
 * a reader would notice being wrong, and priced spans so the Cost card does
 * too: the comparison this seed exists for is between two renders of the same
 * five cards, and a card that resolves to nothing on both of them agrees with
 * itself no matter what it is pointing at.
 */
const TRACE_DURATIONS_MS = [100, 200, 300, 400, 500, 600];
const ERROR_TRACE_COUNT = 2;

/**
 * `claude-haiku-4.5-20251001` at 1M prompt + 1M completion tokens prices at
 * $1/M in + $5/M out = $6.00 per span from the shipped price table — the vector
 * `span-kpi-cards` pins for the same reason. A million of each is what lifts the
 * total clear of `formatCost`'s `<$0.01` floor, so the Cost card renders a real
 * dollar amount rather than a placeholder.
 */
const COST_MODEL = 'claude-haiku-4.5-20251001';
const COST_PROVIDER = 'anthropic';
const PROMPT_TOKENS = 1_000_000;
const COMPLETION_TOKENS = 1_000_000;

const ERROR_INFO = {
  exceptionType: 'ValueError',
  message: 'seeded trace failure',
  traceback: 'seeded trace failure',
};

export interface PinnedOverviewProjectRef {
  /** The project the traces were written to — the `project` fixture's own. */
  project: ProjectRef;
  /** The trace ids, for a test that wants to name them. */
  traceIds: string[];
  /**
   * What the "At a glance" cards must read, card title to rendered string.
   *
   * Only the two counts are pinned. They are the positive control — the proof
   * that the cards resolved this project's data at all — and they are exact
   * integers the formatter cannot move. The three remaining cards are asserted
   * by the spec on their SHAPE (two different latencies, a real dollar amount),
   * because `formatDuration`/`formatCost` round, and pinning "0.4s" or "$36"
   * would make this spec fail for a price-table edit that has nothing to do with
   * whether the seeded view renders what the template renders.
   */
  expectedCardValues: Record<string, string>;
}

export interface PinnedProjectOverviewFixtures {
  pinnedOverviewProject: PinnedOverviewProjectRef;
}

/**
 * The seed shape the server-seeded "Project overview" flow needs (opik#10253,
 * OPIK-9552): a project whose five "At a glance" cards all resolve to
 * non-degenerate numbers, so that "the seeded view reads what the built-in
 * template reads" is a claim about five live aggregates rather than about five
 * placeholders agreeing.
 *
 * Distinct from `projectOverviewTraces`, which seeds the same six durations with
 * no errors and no spans: its own spec asserts `Errors` is `0`, so widening it
 * would break that one, and a project with no cost at all cannot discriminate
 * on the Cost card.
 *
 * Seeded through the REST client rather than the UI, and with each trace's id
 * minted at its own start time: the stats behind the cards window on the id, so
 * a trace whose id disagreed with its timestamps could land outside the
 * dashboard's date range and leave every card reading zero.
 */
export const test = baseTest.extend<PinnedProjectOverviewFixtures>({
  pinnedOverviewProject: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const traceIds: string[] = [];
    try {
      const spans: SpanBatchSeed[] = [];
      for (const [i, durationMs] of TRACE_DURATIONS_MS.entries()) {
        const startTime = new Date(Date.now() - (i + 1) * 60_000);
        const id = uuid7(startTime);
        await backendClient.createTraceWithSource({
          id,
          projectName: project.name,
          name: `${testNamespace}-trace-${i}`,
          // The cards read `/traces/stats` the way the Logs page does; a trace
          // written under any other source is invisible to them and the whole
          // seed would read as zero.
          source: 'sdk',
          input: `${testNamespace} in ${i}`,
          output: `${testNamespace} out ${i}`,
          startTime,
          endTime: new Date(startTime.getTime() + durationMs),
          ...(i < ERROR_TRACE_COUNT ? { errorInfo: ERROR_INFO } : {}),
        });
        traceIds.push(id);
        spans.push({
          id: uuid7(startTime),
          traceId: id,
          name: `${testNamespace}-span-${i}`,
          type: 'llm',
          startTime,
          endTime: new Date(startTime.getTime() + durationMs),
          model: COST_MODEL,
          provider: COST_PROVIDER,
          // No `total_cost`: the server prices the span, so the Cost card's
          // number is the backend's answer rather than one we wrote in.
          usage: {
            prompt_tokens: PROMPT_TOKENS,
            completion_tokens: COMPLETION_TOKENS,
            total_tokens: PROMPT_TOKENS + COMPLETION_TOKENS,
          },
        });
      }
      await backendClient.createSpansBatch({ projectName: project.name, spans });

      // The seed has to be queryable, and non-degenerate, BEFORE the browser
      // opens. A card reading "0" over a seed that never landed is
      // indistinguishable from the regression this spec is looking for, and
      // every assertion downstream is a comparison that two zeroes would
      // satisfy. Polled because ingestion is eventually consistent.
      await expect
        .poll(
          async () => {
            const stats = await backendClient.entityStats({
              entity: 'traces',
              projectId: project.id,
            });
            const named = (name: string) => stats.find((stat) => stat.name === name);
            const duration = named('duration')?.value as
              | { p50?: number; p99?: number }
              | undefined;
            return {
              traces: named('trace_count')?.value ?? null,
              errors: named('error_count')?.value ?? null,
              // Both percentiles have to be present AND different, which is
              // what makes "p50 and p99 disagree" a fact about the seed rather
              // than a hope about the renderer.
              latenciesDiffer:
                typeof duration?.p50 === 'number' &&
                typeof duration?.p99 === 'number' &&
                duration.p50 !== duration.p99,
              costed: ((cost) => typeof cost === 'number' && cost > 0)(
                named('total_estimated_cost_sum')?.value,
              ),
            };
          },
          {
            message:
              'the seeded project must report all five "At a glance" aggregates, non-degenerate, before the dashboard is read',
            timeout: 60_000,
          },
        )
        .toEqual({
          traces: TRACE_DURATIONS_MS.length,
          errors: ERROR_TRACE_COUNT,
          latenciesDiffer: true,
          costed: true,
        });

      const ref: PinnedOverviewProjectRef = {
        project,
        traceIds: [...traceIds],
        expectedCardValues: {
          Traces: String(TRACE_DURATIONS_MS.length),
          Errors: String(ERROR_TRACE_COUNT),
        },
      };
      await testInfo.attach('opik.pinnedOverviewProject', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });
      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo) && traceIds.length > 0) {
        try {
          // Explicit: deleting the project does not take its traces (nor the
          // spans under them), and the run-prefix sweep in global-teardown does
          // not know about either.
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[pinnedOverviewProject fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './environment-split-thread.fixture';
