import { test, expect } from '@e2e/fixtures';
import {
  ALL_METADATA_KEYS,
  ALPHA,
  BETA,
  CONTROL_METADATA_KEY,
  DIGIT_METADATA_KEYS,
  UNMATCHED_VALUE,
} from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendFilter } from '@e2e/core/backend';

/**
 * A metadata filter on a key that starts with a digit selects the rows it
 * names, on the trace listing, on the span listing and in the project's own
 * metrics aggregation (opik#10264 · OPIK-9682).
 *
 * `JsonPathUtils` rendered a dictionary filter's key as an unquoted JSONPath
 * segment, which ClickHouse cannot parse for a segment starting with a digit —
 * `1e5`, `0EGy`, `1_000`, `42`. The fix uses bracket notation for those and
 * keeps the key bound as a query parameter.
 *
 * **What made this worth a permanent test is that it was silent.** The trace
 * and span listings came back EMPTY — a healthy-looking table with no rows and
 * no error anywhere a user looks — and `POST /projects/{id}/metrics` answered
 * HTTP 500, which the Logs page's chart renders as an empty chart rather than
 * as a failure. Nothing told anyone the filter had not run.
 *
 * `traces.filter-traces` is already covered, but only for tags, "with errors"
 * and feedback scores: `trace-filters.spec.ts` opens the Metadata chip and then
 * filters by tag, so no spec in the estate applies a metadata filter at all.
 * This is deliberately a second spec on a covered capability, the same way
 * `online-evaluation-python-dependency-imports.spec.ts` is.
 *
 * Three surfaces, each a different code path over the same seed:
 *
 *  1. **The listings, `=`** — the exact match. Asserted as the WHOLE answer
 *     (`toEqual([oneId])`), never as "my row is in there": a filter that
 *     resolved its path but ignored the value would return all three rows, and
 *     a `find()`-style assertion would pass against it.
 *  2. **The metrics aggregation** — the endpoint that 500'd, asked the same
 *     question with the same filter object, and asserted on both its STATUS and
 *     its numbers. The status is the fix itself; the sum is what says the filter
 *     was applied rather than dropped on the floor.
 *  3. **The Logs table, `contains`** — the chip's own default operator, which is
 *     a different SQL rendering from `=`, and the only one a user reaches.
 *
 * The control (`model_name`, a key starting with a letter) runs through the same
 * assertions in the same loop. It takes the dot-notation branch the fix left
 * alone, so a build where metadata filtering had broken wholesale would fail on
 * it — which is what separates "these four keys now work" from "the filter
 * returns one row for anything".
 */
test.describe(
  'Trace filters — a metadata key that starts with a digit',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    /** The dictionary filter the Metadata chip emits, as the REST layer takes it. */
    const metadataFilter = (
      key: string,
      value: string,
      operator: '=' | 'contains',
    ): BackendFilter => ({
      field: 'metadata',
      type: 'dictionary',
      key,
      operator,
      value,
    });

    test(
      'each digit-leading key selects exactly the one matching trace and span, and a non-matching value selects none',
      { tag: ['@cap:traces.filter-traces'] },
      async ({ digitKeyMetadata, project, backendClient }) => {
        const { alphaTraceId, betaSpanId, traceIds, spanIds } = digitKeyMetadata;

        for (const key of ALL_METADATA_KEYS) {
          const label =
            key === CONTROL_METADATA_KEY ? `"${key}" (the letter-leading control)` : `"${key}"`;

          await test.step(`Trace listing, metadata ${label} = ${ALPHA}`, async () => {
            expect(
              await backendClient.listTraceIds({
                projectId: project.id,
                filters: [metadataFilter(key, ALPHA, '=')],
              }),
              `the whole trace listing under metadata ${key} = ${ALPHA}: every seeded trace ` +
                'carries this key, so only the VALUE can narrow it to one — three ids here ' +
                'means the key resolved but the value was ignored, and none means the ' +
                "JSONPath did not parse (the pre-fix answer, with no error anywhere)",
            ).toEqual([alphaTraceId]);
          });

          await test.step(`Span listing, metadata ${label} = ${BETA}`, async () => {
            expect(
              await backendClient.listSpanIds({
                projectId: project.id,
                filters: [metadataFilter(key, BETA, '=')],
              }),
              `the whole span listing under metadata ${key} = ${BETA} — asserted on a ` +
                'DIFFERENT value from the trace side, so a filter wired to the wrong ' +
                'collection cannot pass both',
            ).toEqual([betaSpanId]);
          });

          await test.step(`Neither listing matches metadata ${label} = ${UNMATCHED_VALUE}`, async () => {
            // 200-with-nothing, not an error: the pre-fix failure mode on the
            // listings was ALSO an empty list, so "empty" only means anything
            // beside the positive assertions above.
            expect(
              await backendClient.listTraceIds({
                projectId: project.id,
                filters: [metadataFilter(key, UNMATCHED_VALUE, '=')],
              }),
              `no trace carries ${key} = ${UNMATCHED_VALUE}, and asking is answered with an ` +
                'empty list rather than refused',
            ).toEqual([]);
            expect(
              await backendClient.listSpanIds({
                projectId: project.id,
                filters: [metadataFilter(key, UNMATCHED_VALUE, '=')],
              }),
              `and no span does either`,
            ).toEqual([]);
          });
        }

        await test.step('Unfiltered, both collections still answer everything', async () => {
          // The closing control. Every assertion above is "exactly one row" or
          // "no rows", and a backend that had started refusing this project's
          // reads outright would satisfy the second kind perfectly.
          expect(
            [...(await backendClient.listTraceIds({ projectId: project.id }))].sort(),
            'the unfiltered trace listing still holds all three seeded traces',
          ).toEqual([...traceIds].sort());
          expect(
            [...(await backendClient.listSpanIds({ projectId: project.id }))].sort(),
            'and the unfiltered span listing all three seeded spans',
          ).toEqual([...spanIds].sort());
        });
      },
    );

    test(
      'project metrics answer 200 under the same filter, counting only the matching trace',
      { tag: ['@cap:traces.filter-traces'] },
      async ({ digitKeyMetadata, project, backendClient }) => {
        const { traceCount } = digitKeyMetadata;

        /** The sum of every point in every series the aggregation answered. */
        const sumOf = (series: Array<{ points: Array<{ value: number | null }> }>): number =>
          series.reduce(
            (total, s) => total + s.points.reduce((acc, p) => acc + (p.value ?? 0), 0),
            0,
          );

        // A day back and no upper bound, which is the branch every date-range
        // preset ending today takes. The seed is written at "now", so this
        // window holds all of it on either branch.
        const intervalStart = new Date(Date.now() - 24 * 60 * 60 * 1000);

        const unfiltered = await test.step('Unfiltered, the project counts its three traces', async () => {
          const answer = await backendClient.projectMetric({
            projectId: project.id,
            metricType: 'TRACE_COUNT',
            interval: 'DAILY',
            intervalStart,
          });
          expect(answer.status, `the unfiltered aggregation: ${answer.message}`).toBe(200);
          // The positive control, and the reason the filtered sum below means
          // anything: without it, "the filtered answer sums to 1" would be
          // satisfied just as well by an endpoint that had stopped counting.
          expect(
            sumOf(answer.series),
            'the unfiltered TRACE_COUNT series sums to the three seeded traces',
          ).toBe(traceCount);
          return answer;
        });
        expect(
          unfiltered.series.length,
          'and it answered with at least one series to sum over',
        ).toBeGreaterThan(0);

        for (const key of ALL_METADATA_KEYS) {
          const label =
            key === CONTROL_METADATA_KEY ? `"${key}" (the letter-leading control)` : `"${key}"`;

          await test.step(`Metrics under metadata ${label} = ${ALPHA}`, async () => {
            const answer = await backendClient.projectMetric({
              projectId: project.id,
              metricType: 'TRACE_COUNT',
              interval: 'DAILY',
              intervalStart,
              traceFilters: [metadataFilter(key, ALPHA, '=')],
            });

            // THE assertion of this test. Pre-fix this exact request answered
            // HTTP 500 for each of the four digit-leading keys, and the Logs
            // page draws that as an empty chart rather than as an error.
            expect(
              answer.status,
              `metadata ${key} = ${ALPHA} must not fail the aggregation — this is the HTTP ` +
                `500 opik#10264 fixed, and it reaches a user as a blank chart: ${answer.message}`,
            ).toBe(200);
            expect(
              sumOf(answer.series),
              `and the filtered series counts only the one matching trace — ${traceCount} ` +
                'here would mean the filter was accepted and then dropped, which is the ' +
                'failure a status-only assertion would miss',
            ).toBe(1);
          });
        }
      },
    );

    test(
      'the Logs table narrows to the matching row when the Metadata chip is keyed to a digit-leading key',
      { tag: ['@cap:traces.filter-traces'] },
      async ({ digitKeyMetadata, project, page }) => {
        // Room for the two stood-off reloads `waitForReady` makes when a list
        // read is shed, which the 90s default test budget does not leave.
        test.setTimeout(300_000);

        const logs = new LogsPage(page);
        const { alphaTraceId, traceIds, traceCount } = digitKeyMetadata;
        const otherTraceIds = traceIds.filter((id) => id !== alphaTraceId);

        await test.step('Open Logs and confirm every seeded trace is listed', async () => {
          await logs.goto(project.id);
          // 90s rather than the POM's default: the fixture has already proved
          // the seed is queryable over the API, so what is being waited on here
          // is the TABLE's own read — a different query, on a shared staging
          // workspace whose list reads are rate limited per workspace. Observed
          // coming back empty under parallel load, which `waitForReady` recovers
          // from with a stood-off reload; the default 15s does not leave room
          // for one. The same budget the neighbouring genai-parts and
          // large-payload specs give it, for the same reason.
          await logs.waitForReady({ timeout: 90_000 });
          await expect(logs.traceRows).toHaveCount(traceCount);
        });

        await test.step('The Metadata chip is on the bar already', async () => {
          // Asserted rather than pinned. Metadata is in
          // `TRACE_DEFAULT_PINNED_CHIPS` alongside `with_errors` and `tags`, so
          // routing this through the "All filters" manager the way the feedback
          // -score spec has to would TOGGLE it — the menu item is a pin switch,
          // and clicking an already-pinned chip's item takes it off the bar.
          await expect(
            logs.filterChip('metadata'),
            'the Metadata chip is pinned by default, so the filter can be applied directly',
          ).toBeVisible();
        });

        // One digit-leading key through the UI rather than all four: the
        // per-key sweep is the API test's job above, and this one is about the
        // chip's own `contains` rendering reaching the table at all. `1e5` is
        // the worst of the four — it is the one ClickHouse reads as a number.
        const key = DIGIT_METADATA_KEYS[0];

        await test.step(`Filter by metadata "${key}" containing "${ALPHA}"`, async () => {
          await logs.applyKeyedFilter('metadata', key, ALPHA);

          // Settle on the page's OWN record of the filter before reading the
          // table, and assert what it filed. The key cell is an autocomplete
          // whose options list arrives asynchronously and re-renders the cell
          // when it does, so a `fill()`ed key can still be a draft when the
          // value is typed — under parallel load this spec saw the table come
          // back empty for exactly that reason. The URL is where the chip
          // commits, so waiting here removes the race, and asserting the
          // committed operator/key/value means a chip that filed a PARTIAL key
          // fails naming what it filed rather than as a bare empty table.
          const filters = await logs.waitForUrlFilters('traces', (f) => f.length === 1);
          expect(filters[0], 'the filter the Traces table committed').toMatchObject({
            field: 'metadata',
            type: 'dictionary',
            key,
            // The chip's own default, and a different SQL rendering from the
            // `=` the API tests above drive.
            operator: 'contains',
            value: ALPHA,
          });

          // Settled on the NARROWING first, with the same budget the opening
          // read gets: this is one more trip through the rate-limited list
          // endpoint, and a shed read leaves the table showing either nothing
          // or its pre-filter rows until react-query's retry lands. Waiting on
          // the count rather than on the row means both of those states are
          // waited THROUGH rather than mistaken for an answer.
          await expect(
            logs.traceRows,
            'the filtered table settles on exactly one row',
          ).toHaveCount(1, { timeout: 90_000 });

          // …and only then WHICH row. Pinned by id, not by count: a filter that
          // returned the right NUMBER of wrong rows is the silent failure this
          // coverage exists for, and the count assertion above cannot see it.
          await expect(
            logs.traceRow(alphaTraceId),
            'and it is the alpha trace, not merely one row',
          ).toBeVisible();
          for (const id of otherTraceIds) {
            await expect(logs.traceRow(id)).toBeHidden();
          }

          // The stat card reads from `/traces/stats`, a different query from the
          // table's listing and one the same JSONPath is rendered into. A table
          // that narrowed while the count disagreed is a real disagreement —
          // polled because the two reads land independently.
          await expect
            .poll(() => logs.countTraces(), {
              message: 'the Traces stat card agrees with the table it sits above',
              timeout: 60_000,
            })
            .toBe(1);
        });

        await test.step('Clear the filter and verify the full set returns', async () => {
          await logs.clearAllFilters();

          // The closing control: without it, every assertion above would be
          // satisfied by a table that had stopped listing this project at all.
          // Given the same room as the opening read, for the same reason — this
          // is another trip through the rate-limited list endpoint.
          await expect(logs.traceRows).toHaveCount(traceCount, { timeout: 90_000 });
          await expect
            .poll(() => logs.countTraces(), {
              message: 'and the stat card is back to the full set too',
              timeout: 60_000,
            })
            .toBe(traceCount);
        });
      },
    );
  },
);
