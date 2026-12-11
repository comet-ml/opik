import { test, expect } from '@e2e/fixtures';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
} from '@e2e/pom/project-dashboards.page';
import { displayedCost } from '@e2e/core/money';
import { displayedDuration } from '@e2e/core/duration';
import type { ProjectStatRef } from '@e2e/core/backend';

/**
 * The Cost and latency cards on the seeded Project overview (opik#10257,
 * OPIK-9552).
 *
 * `project-overview-seed.spec.ts` reads all five "At a glance" cards through
 * `kpiCardValues()` and asserts only `Traces` and `Errors`. `Cost`,
 * `Latency (p50)` and `Latency (p99)` are therefore rendered by a spec and
 * checked by nobody — on what this release makes the project's default landing
 * page. That is textbook silent wrongness: a wrong percentile or a wrong total
 * reads as plausible for weeks.
 *
 * ## The oracle, and why it is two oracles
 *
 * Every card is checked twice over, against two things that can only agree if
 * the product is right:
 *
 * 1. **Against the API the card itself reads.** The widget asks
 *    `GET /v1/private/traces/stats` for `duration` and
 *    `total_estimated_cost_sum` and formats the answer with `formatDuration` /
 *    `formatCost`; the spec asks the same endpoint and formats it with
 *    `core/duration.ts` / `core/money.ts`, which mirror those two functions. A
 *    card wired to the wrong stat, or formatted with the wrong precision,
 *    fails here.
 * 2. **Against the seed, independently of the API.** The latency percentiles
 *    are re-derived from the six seeded durations by linear interpolation, and
 *    the cost total from the per-trace costs the backend priced one at a time.
 *    So a backend that answered the same wrong number to both the page and the
 *    spec fails here.
 *
 * The prices themselves are never hard-coded: the expected cost is the sum the
 * server resolved per trace, read back by the fixture. A price table that moves
 * must not turn this red.
 *
 * ## Why these six durations
 *
 * 100–600ms, so the interpolated p50 (350ms) and p99 (595ms) are NOT any single
 * trace's duration and are not each other. A p99 wired to the p50 query, or a
 * percentile reporting a member of the set instead of an interpolation, cannot
 * pass. They also sit in `formatDuration`'s one-decimal band, where 350ms
 * renders `0.4s` and 595ms renders `0.6s` — so the card text is also proof the
 * rounding is the app's and not the raw millisecond value.
 */
test.describe(
  'Project overview — cost and latency cards',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test.slow();

    /** `quantile`'s linear interpolation over a sorted sample, as ClickHouse computes it. */
    const interpolatedQuantile = (samples: number[], q: number): number => {
      const sorted = [...samples].sort((a, b) => a - b);
      const position = q * (sorted.length - 1);
      const lower = Math.floor(position);
      const upper = Math.ceil(position);
      return sorted[lower] + (sorted[upper] - sorted[lower]) * (position - lower);
    };

    /**
     * One stat out of a `/traces/stats` answer, asserted PRESENT before it is
     * read.
     *
     * The endpoint's real answer for a query that matches nothing is
     * `{"stats": []}` rather than a list of zeros, so a helper that defaulted a
     * missing stat would turn "the server reported nothing" into a number the
     * card could be compared against and pass.
     */
    const statValue = (stats: ProjectStatRef[], name: string): unknown => {
      const stat = stats.find((entry) => entry.name === name);
      expect(stat, `the stats read must carry a "${name}" entry`).toBeDefined();
      return stat!.value;
    };

    test(
      'the Cost and latency cards equal the project\'s own aggregates',
      { tag: ['@cap:dashboards.open-dashboard'] },
      async ({ projectOverviewTraces, backendClient, page }) => {
        const { project, traceCount, durationsMs, traceCosts, costSum } = projectOverviewTraces;
        const dash = new ProjectDashboardsPage(page, project.id);

        const stats = await test.step('Read the stats the cards are built from', async () => {
          const read = await backendClient.entityStats({
            entity: 'traces',
            projectId: project.id,
          });
          // The project is this run's own and holds nothing but the seed, so
          // this count is what makes the whole read a closed set: an aggregate
          // computed over more or fewer traces than were seeded would agree
          // with neither the page nor the interpolation below.
          expect(
            statValue(read, 'trace_count'),
            'the stats read covers exactly the seeded traces',
          ).toBe(traceCount);
          return read;
        });

        const { p50, p99 } = await test.step('The API percentiles are the interpolated quantiles of the seed', async () => {
          const duration = statValue(stats, 'duration') as {
            p50?: number;
            p90?: number;
            p99?: number;
          };
          // Asserted present rather than defaulted: `duration` is the one
          // PERCENTAGE-typed stat and arrives as an object, so a response that
          // carried the entry with its percentiles missing would otherwise be
          // compared as `undefined` and read as an ordinary mismatch.
          expect(typeof duration.p50, 'the duration stat carries a p50').toBe('number');
          expect(typeof duration.p99, 'the duration stat carries a p99').toBe('number');
          // `toBeCloseTo` rather than `toBe`, and only to absorb binary
          // representation: the interpolation is exact arithmetic over integers
          // (350 and 595 for this seed), so six decimal places is still an
          // equality assertion in every way that matters.
          expect(duration.p50!, `p50 of [${durationsMs}] interpolates to 350ms`).toBeCloseTo(
            interpolatedQuantile(durationsMs, 0.5),
            6,
          );
          expect(duration.p99!, `p99 of [${durationsMs}] interpolates to 595ms`).toBeCloseTo(
            interpolatedQuantile(durationsMs, 0.99),
            6,
          );
          expect(
            duration.p50,
            'and the two percentiles are different aggregates, not one query answering twice',
          ).not.toBe(duration.p99);
          return { p50: duration.p50!, p99: duration.p99! };
        });

        await test.step('The API cost total is the sum of the per-trace costs', async () => {
          expect(
            traceCosts.map((entry) => entry.cost).filter((cost) => cost > 0),
            'every seeded trace was priced, so the total is a sum over all six',
          ).toHaveLength(traceCount);
          expect(
            statValue(stats, 'total_estimated_cost_sum'),
            'the rolled-up total equals the sum the backend priced trace by trace',
          ).toBeCloseTo(costSum, 6);
        });

        const cards = await test.step('Open the seeded Project overview and read its cards', async () => {
          const seeded = await dash.gotoAndAwaitSeed();
          expect(
            seeded.defaults.map((entry) => entry.name),
            "the project's seeded default",
          ).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
          await dash.openFromList(DEFAULT_PROJECT_VIEW_NAME, seeded.defaults[0].id);
          await dash.waitForDashboard(DEFAULT_PROJECT_VIEW_NAME);
          return dash.kpiCardValues();
        });

        await test.step('The latency cards render the percentiles the way the app formats them', async () => {
          expect(cards['Latency (p50)'], 'the p50 card').toBe(displayedDuration(p50));
          expect(cards['Latency (p99)'], 'the p99 card').toBe(displayedDuration(p99));
          expect(
            cards['Latency (p50)'],
            'and the two cards disagree, as the two percentiles do',
          ).not.toBe(cards['Latency (p99)']);
        });

        await test.step('The Cost card renders the project total', async () => {
          expect(cards['Cost'], 'the Cost card').toBe(displayedCost(costSum));
        });

        await test.step('The cards the existing seed spec already covers still agree', async () => {
          // Cheap, and it is the positive control for the three above: a card
          // reader that silently returned the wrong widget's value would have
          // to get these wrong too.
          expect(cards['Traces'], 'the Traces card counts the seeded traces').toBe(
            String(traceCount),
          );
          expect(cards['Errors'], 'none of the seeded traces errored').toBe('0');
        });
      },
    );
  },
);
