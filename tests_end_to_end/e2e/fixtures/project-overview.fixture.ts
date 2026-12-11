import { test as baseTest, expect } from './emptied-source-versions.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type ProjectRef } from '../core/backend';

/**
 * Six traces, 100–600ms apart, in a project of their own.
 *
 * Six rather than one so the "At a glance" cards resolve to numbers a reader
 * would notice being wrong, and six *different* durations so the two latency
 * percentiles are genuinely two different aggregates — six identical ones would
 * also be what a p99 wired to the p50 query reported.
 *
 * The set is also chosen so neither percentile is one of its members: the
 * interpolated p50 of these six is 350ms and the p99 is 595ms, so a card that
 * reported any single trace's duration — the plausible way for a percentile to
 * be wrong — cannot match.
 */
const TRACE_DURATIONS_MS = [100, 200, 300, 400, 500, 600];

/**
 * One priced LLM span per trace, so the overview's Cost card has something to
 * report and the per-trace cost roll-up is the server's own arithmetic.
 *
 * A million tokens of each kind, for the reason `model-cost-spans` gives: at a
 * realistic token count every resolved price renders as `formatCost`'s
 * `<$0.01` floor, which no assertion could tell from another. A million clears
 * the floor by enough that the sum renders as an exact dollar amount.
 *
 * `total_cost` is deliberately NOT sent. The price has to be the server's
 * answer from its own table — a seed that supplied the number would make the
 * Cost card a test of the fixture's arithmetic rather than of the product's.
 */
const SPAN_USAGE = { prompt_tokens: 1_000_000, completion_tokens: 1_000_000 } as const;

/** A model the shipped price table resolves, under a provider `CostService` maps. */
const PRICED_MODEL = { model: 'gpt-4o', provider: 'openai' } as const;

export interface ProjectOverviewTracesRef {
  /** The project the traces were written to — the `project` fixture's own. */
  project: ProjectRef;
  /**
   * How many traces the project holds, as the "Traces" card must report it.
   *
   * Carried rather than left to the spec to recount: it is the positive control
   * for every other card reading, so it has to be the number the fixture
   * actually wrote and verified, not a literal the spec repeats.
   */
  traceCount: number;
  /**
   * Every trace's duration in milliseconds, in the order they were written.
   *
   * Exposed so a latency assertion can re-derive the percentiles it expects
   * from the seed rather than hard-coding 350 and 595 — the numbers and the
   * reason they are those numbers then live in one place.
   */
  durationsMs: number[];
  /**
   * Each trace's id paired with the cost the SERVER resolved for it.
   *
   * Read back rather than computed: the price table moves, so a hard-coded
   * expectation would start failing for a reason that has nothing to do with
   * the dashboard. The fixture's contribution is that every one of them is
   * non-zero, which is what makes the Cost card's number meaningful at all.
   */
  traceCosts: Array<{ traceId: string; cost: number }>;
  /** The sum of `traceCosts`, which is what the Cost card totals. */
  costSum: number;
}

export interface ProjectOverviewFixtures {
  projectOverviewTraces: ProjectOverviewTracesRef;
}

/**
 * A project with enough traces for the seeded Project overview's stats cards to
 * show real numbers — including a priced LLM span per trace, so the Cost and
 * latency cards are reconcilable and not merely populated.
 *
 * Seeded through the REST client rather than the UI for the usual reason, and
 * with each trace's id minted at its own start time: the stats behind the cards
 * window on the id, so a trace whose id disagreed with its timestamps could land
 * outside the dashboard's date range and leave the cards reading zero.
 */
export const test = baseTest.extend<ProjectOverviewFixtures>({
  projectOverviewTraces: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const traceIds: string[] = [];
    try {
      for (const [i, durationMs] of TRACE_DURATIONS_MS.entries()) {
        const startTime = new Date(Date.now() - (i + 1) * 60_000);
        const endTime = new Date(startTime.getTime() + durationMs);
        const id = uuid7(startTime);
        await backendClient.createTraceWithSource({
          id,
          projectName: project.name,
          name: `${testNamespace}-trace-${i}`,
          // The cards read `/traces/stats` with a `source = sdk` filter, as the
          // Logs page does; a trace written under any other source is invisible
          // to them and the whole seed would read as zero.
          source: 'sdk',
          input: `${testNamespace} in ${i}`,
          output: `${testNamespace} out ${i}`,
          startTime,
          endTime,
        });
        traceIds.push(id);
        // The span's own id is minted at the trace's start time for the same
        // reason the trace's is: span reads window on the id too, and a span
        // outside the window prices nothing into the trace's roll-up.
        await backendClient.createSpansBatch({
          projectName: project.name,
          spans: [
            {
              id: uuid7(startTime),
              traceId: id,
              name: `${testNamespace}-llm-${i}`,
              type: 'llm',
              ...PRICED_MODEL,
              usage: { ...SPAN_USAGE },
              startTime,
              endTime,
            },
          ],
        });
      }

      // The seed has to be queryable before the browser opens, or a card
      // reading "0" would be indistinguishable from the regression this spec is
      // looking for. Polled because trace ingestion is eventually consistent.
      await expect
        .poll(async () => (await backendClient.listTraceIds({ projectId: project.id })).length, {
          message: `the ${TRACE_DURATIONS_MS.length} seeded traces must be queryable before the dashboard is read`,
          timeout: 60_000,
        })
        .toBe(TRACE_DURATIONS_MS.length);

      // Pricing is a separate, later write than the span itself, so a cost read
      // straight after ingestion legitimately answers null. Polled until every
      // trace has one: a single unpriced trace would make the Cost card's total
      // a smaller number that still looked plausible.
      const traceCosts: Array<{ traceId: string; cost: number }> = [];
      await expect
        .poll(
          async () => {
            traceCosts.length = 0;
            for (const traceId of traceIds) {
              const spans = await backendClient.listSpanCosts({
                projectId: project.id,
                traceId,
              });
              const cost = spans.reduce((sum, span) => sum + (span.totalEstimatedCost ?? 0), 0);
              traceCosts.push({ traceId, cost });
            }
            return traceCosts.filter((entry) => entry.cost > 0).length;
          },
          {
            message:
              'every seeded trace must carry a server-resolved cost before the Cost card is read',
            timeout: 120_000,
          },
        )
        .toBe(TRACE_DURATIONS_MS.length);

      const ref: ProjectOverviewTracesRef = {
        project,
        traceCount: TRACE_DURATIONS_MS.length,
        durationsMs: [...TRACE_DURATIONS_MS],
        traceCosts: [...traceCosts],
        costSum: traceCosts.reduce((sum, entry) => sum + entry.cost, 0),
      };
      await testInfo.attach('opik.projectOverviewTraces', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });
      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo) && traceIds.length > 0) {
        try {
          // Explicit: deleting the project does not take its traces, and the
          // run-prefix sweep in global-teardown does not know about them. The
          // spans go with their traces.
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[projectOverviewTraces fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './emptied-source-versions.fixture';
