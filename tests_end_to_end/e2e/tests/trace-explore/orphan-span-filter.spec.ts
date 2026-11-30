import {
  test,
  expect,
  ORPHANS_CHIP_ID,
  ORPHANS_CHIP_LABEL,
  SPANS_DEFAULT_PINNED_CHIPS,
} from '@e2e/fixtures';
import type { BackendFilter, ProjectStatRef } from '@e2e/core/backend';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * The span `trace` existence filter, and the "Orphans (Missing trace)" chip the
 * Spans tab pins in front of it (opik#9865 · OPIK-8513).
 *
 * Spans can be ingested without their trace — a producer whose trace write never
 * landed, a partial export, a retention sweep that took the trace. Until this
 * change there was no way to ask for them: they sat in the Spans table
 * indistinguishable from any other row, and opening one showed an empty panel.
 *
 * Both surfaces, because they ask the question differently and only one of them
 * is reachable from the other. The API half pins the exact id set on each side
 * of the filter, the refusal of an operator the field cannot serve, and the
 * cross-project span that must NOT read as an orphan. The UI half pins the chip
 * the user actually clicks: that it is pinned by default on the Spans tab and
 * offered nowhere else, the wire shape it emits, and that the table it narrows
 * agrees with the API id-for-id.
 *
 * The two halves also drive different branches of the same SQL. `SPAN_HAS_TRACE_DB`
 * bounds its inner trace lookup by the window the span query itself is bounded
 * by, and `bindSpanTraceWindow` turns each side of that bound off when the
 * request does not carry it — the API reads here send no window, the page's
 * reads send a `past7days` one.
 */

/**
 * The filter the Orphans chip emits, field for field.
 *
 * Spelled out rather than built from the chip definition, because the SHAPE is
 * under test: `booleanToFilters` falls back to `type: ""` for a definition with
 * no `columnType`, and the orphans chip has none. `SpanFilter`'s `@JsonCreator`
 * never reads `type`, so the empty string is harmless — but it is the one
 * wire-shape oddity in this change, and every read downstream has to tolerate
 * it. The API half sends exactly what the page sends, empty `key`/`value`
 * included, so a server that started validating `type` fails here rather than
 * only in the browser.
 */
const ORPHAN_FILTER = {
  id: ORPHANS_CHIP_ID,
  field: 'trace',
  type: '',
  operator: 'is_empty',
  key: '',
  value: '',
} as const;

/** The complement: spans whose trace exists somewhere in the workspace. */
const NON_ORPHAN_FILTER = { ...ORPHAN_FILTER, operator: 'is_not_empty' } as const;

/**
 * `=` on the same field. An existence field supports only the two no-value
 * operators (`FieldType.EXISTENCE` in `FiltersFactory`), so this must be
 * refused — a 200 carrying rows would mean the filter had been dropped and the
 * table silently showed the unfiltered project.
 */
const UNSUPPORTED_OPERATOR_FILTER = {
  ...ORPHAN_FILTER,
  operator: '=',
  value: 'anything',
} as const;

const sorted = (ids: readonly string[]): string[] => [...ids].sort();

/**
 * One named stat from a `/spans/stats` answer, asserted present before it is
 * read.
 *
 * The endpoint answers `{"stats": []}` rather than a zeroed count for a query
 * that matched nothing, so a reader that defaulted a missing `span_count` to 0
 * would turn "the server reported nothing" into a passing number — which is
 * exactly what a filter the stats query failed to apply would look like.
 */
const countStat = (stats: ProjectStatRef[], name: string): number => {
  const stat = stats.find((candidate) => candidate.name === name);
  expect(
    stat,
    `the stats answer must carry '${name}' — an empty stats list is what this endpoint ` +
      'returns when it matched nothing, and must not read as zero',
  ).toBeDefined();
  expect(typeof stat!.value, `'${name}' must be a number`).toBe('number');
  return stat!.value as number;
};

test.describe(
  'Logs spans — the Orphans (Missing trace) filter',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    /** Six spans, two traces, two projects, an ingestion poll and a page walk. */
    test.setTimeout(300_000);

    test(
      'partitions the project into exactly the traceless spans and their complement',
      { tag: ['@cap:traces.orphan-span-filter'] },
      async ({ missingTraceSpans, project, backendClient }) => {
        const seed = missingTraceSpans;

        await test.step('Unfiltered, the project holds exactly the six seeded spans', async () => {
          // The baseline both halves of the partition are measured against: if
          // the project held a seventh span, "three and three" could be right
          // about the filter and wrong about the population.
          const all = await backendClient.listSpanIdsByFilter({ projectId: project.id });
          expect(all.status, `the unfiltered listing answered: ${all.message}`).toBe(200);
          expect(all.total, 'the envelope counts the whole seed').toBe(seed.allIds.length);
          expect(sorted(all.ids), 'every seeded span, and nothing else').toEqual(
            sorted(seed.allIds),
          );
        });

        await test.step('`trace is_empty` returns exactly the three traceless spans', async () => {
          const orphans = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [ORPHAN_FILTER],
          });
          expect(orphans.status, `is_empty answered: ${orphans.message}`).toBe(200);
          // The whole answer, not "mine is in it": a lookup that matched nothing
          // would answer with every span, and one that matched too much would
          // still contain the three. Both halves — the envelope's count and the
          // id set — because a row dropped between them is this endpoint's own
          // silent failure mode.
          expect(orphans.total, 'the envelope counts the orphans').toBe(seed.orphanIds.length);
          expect(sorted(orphans.ids), 'the orphan spans, exactly').toEqual(
            sorted(seed.orphanIds),
          );
        });

        await test.step('`trace is_not_empty` returns exactly the complement', async () => {
          const traced = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [NON_ORPHAN_FILTER],
          });
          expect(traced.status, `is_not_empty answered: ${traced.message}`).toBe(200);
          expect(traced.total, 'the envelope counts the complement').toBe(seed.tracedIds.length);
          expect(sorted(traced.ids), 'the spans whose trace exists, exactly').toEqual(
            sorted(seed.tracedIds),
          );
          // Stated as a partition as well as as two sets: the two answers must
          // between them account for the whole project with no span in both,
          // which is the property a filter that silently dropped a row breaks
          // without either set looking wrong on its own.
          expect(
            sorted([...seed.orphanIds, ...seed.tracedIds]),
            'the two halves partition the project',
          ).toEqual(sorted(seed.allIds));
        });

        await test.step('A span whose trace lives in another project is not an orphan', async () => {
          // THE discriminating assertion. `SPAN_HAS_TRACE_DB` resolves the trace
          // by workspace and bounds only the INNER lookup to the queried
          // project's spans. A build that bounded the outer `SELECT id FROM
          // traces` to the project as well would call this span an orphan — and
          // would still pass every assertion above that only involves traces
          // logged alongside their spans.
          const traced = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [NON_ORPHAN_FILTER],
          });
          expect(
            traced.ids,
            'the cross-project span is counted as having a trace',
          ).toContain(seed.idOf.crossProject);

          const orphans = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [ORPHAN_FILTER],
          });
          expect(
            orphans.ids,
            'and is excluded from the orphans, whose trace is in the other project',
          ).not.toContain(seed.idOf.crossProject);
        });

        await test.step('The cursor-paged search answers the same two sets', async () => {
          // `POST /v1/private/spans/search` is a different query from the
          // offset listing — its own window, its own cursor — built from the
          // same `FilterQueryBuilder`. A filter honoured by one says nothing
          // about the other, and this is the read the SDK's span export uses.
          const orphanIds = await backendClient.searchSpanIds({
            projectId: project.id,
            limit: 100,
            filters: [ORPHAN_FILTER],
          });
          expect(sorted(orphanIds), 'the stream returns the orphan spans, exactly').toEqual(
            sorted(seed.orphanIds),
          );

          const tracedIds = await backendClient.searchSpanIds({
            projectId: project.id,
            limit: 100,
            filters: [NON_ORPHAN_FILTER],
          });
          expect(sorted(tracedIds), 'and the complement, exactly').toEqual(
            sorted(seed.tracedIds),
          );
        });

        await test.step('The spans stats read agrees with the listing under the filter', async () => {
          // The numbers rendered beside the table come from `/spans/stats`, a
          // third query again. A stats read left on the unfiltered population
          // renders as convincingly as a correct one.
          const spanStats = (filters?: BackendFilter[]) =>
            backendClient.entityStats({
              entity: 'spans',
              projectId: project.id,
              ...(filters === undefined ? {} : { filters }),
            });

          expect(
            countStat(await spanStats([ORPHAN_FILTER]), 'span_count'),
            'span_count under is_empty',
          ).toBe(seed.orphanIds.length);
          expect(
            countStat(await spanStats([NON_ORPHAN_FILTER]), 'span_count'),
            'span_count under is_not_empty',
          ).toBe(seed.tracedIds.length);
          // The unfiltered read in the same breath: two halves that sum to the
          // whole is a stronger statement than either number alone, and it is
          // the stats query's own baseline rather than the listing's.
          expect(
            countStat(await spanStats(), 'span_count'),
            'span_count unfiltered',
          ).toBe(seed.allIds.length);
        });

        await test.step('An operator the field cannot serve is refused, not dropped', async () => {
          const refused = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [UNSUPPORTED_OPERATOR_FILTER],
          });
          // 400 specifically. A 200 would mean the filter was ignored and the
          // caller was handed the unfiltered project; a 500 would mean the
          // validation map has no entry for the new field type at all.
          expect(refused.status, `\`=\` on the trace field answered: ${refused.message}`).toBe(
            400,
          );
          expect(refused.message, 'the rejection names the field').toContain('trace');
        });
      },
    );

    test(
      'the Orphans chip is pinned on the Spans tab only, and narrows the table to the API’s answer',
      { tag: ['@cap:traces.orphan-span-filter'] },
      async ({ missingTraceSpans, project, backendClient, page }) => {
        const seed = missingTraceSpans;
        const logs = new LogsPage(page);

        await test.step('Open Logs in its Spans view', async () => {
          await logs.gotoSpans(project.id, {
            timeRange: seed.timeRangePreset,
            size: 25,
          });
          // Asserted rather than assumed: `logsType` is persisted per project,
          // and a spec that inherited the other tab would be reading the Traces
          // chip bar while claiming to read the Spans one.
          expect(await logs.activeLogsTab(), 'the tab the view opened on').toBe('spans');
          await expect(
            logs.spanRow(seed.idOf.orphanRoot),
            'the seeded spans are listed before any filter is applied',
          ).toHaveCount(1);
        });

        await test.step('The chip is pinned by default, without opening "All filters"', async () => {
          expect(
            await logs.readPinnedChipIds('spans'),
            'the Spans pinned set, whole — a new chip must be added, not swapped in',
          ).toEqual([...SPANS_DEFAULT_PINNED_CHIPS]);
          await expect(
            logs.filterChip(ORPHANS_CHIP_ID),
            'the Orphans chip is on the bar already',
          ).toHaveCount(1);
          await expect(logs.filterChip(ORPHANS_CHIP_ID), 'and reads its label').toHaveText(
            ORPHANS_CHIP_LABEL,
          );
        });

        await test.step('Toggling it writes exactly one spans filter, and nothing to the Traces table', async () => {
          await logs.toggleBooleanFilter(ORPHANS_CHIP_ID);

          const spanFilters = await logs.waitForUrlFilters('spans', (f) => f.length === 1);
          // The whole object, not a subset: the empty `type` is the wire-shape
          // oddity this change introduces, and `toMatchObject` would pass
          // against a build that had started sending a real column type — a
          // different payload for every downstream read to accept.
          expect(spanFilters[0], 'the filter the Spans table received').toEqual(ORPHAN_FILTER);

          // Absent, not empty. The chip belongs to the Spans bar alone, so a
          // write to the table the user is not looking at is the failure this
          // rules out — and `[]` would be a write.
          expect(
            await logs.readUrlFilters('traces'),
            'the Traces table must not have been filtered',
          ).toBeNull();
          expect(await logs.activeLogsTab(), 'the tab stays on Spans').toBe('spans');
        });

        await test.step('The table holds exactly the orphan spans the API returns', async () => {
          const fromApi = await backendClient.listSpanIdsByFilter({
            projectId: project.id,
            filters: [ORPHAN_FILTER],
          });
          expect(fromApi.status, `the listing answered: ${fromApi.message}`).toBe(200);

          // Waited on first: the table keeps the unfiltered rows on screen until
          // the filtered read answers, so reading at once can catch the
          // pre-filter population.
          await expect(
            logs.spanRow(seed.idOf.tracedRoot),
            'a span whose trace exists is excluded',
          ).toHaveCount(0);
          await expect(
            logs.spanRow(seed.idOf.crossProject),
            'and so is the one whose trace is in another project',
          ).toHaveCount(0);

          expect(
            sorted(await logs.readRowIdsOnPage()),
            'every row the filtered table holds matches the API id-for-id',
          ).toEqual(sorted(fromApi.ids));
          // The footer reports the population from the listing's own envelope
          // rather than from the rows on screen, so the two agreeing is what
          // rules out a read that lost rows between count and content.
          expect(
            await logs.readPaginationSummary(),
            'the footer reports the orphan population',
          ).toEqual({ from: 1, to: seed.orphanIds.length, total: seed.orphanIds.length });
        });

        await test.step('The Traces tab offers no such chip at all', async () => {
          // The control for the pin assertion. Without it, "the Orphans chip is
          // pinned" is satisfied by a build that pins it on every tab — and the
          // field is a span-only existence check, so a Traces chip would emit a
          // filter the traces endpoint has no field for.
          await logs.gotoTraces(project.id, { timeRange: seed.timeRangePreset });
          expect(await logs.activeLogsTab(), 'the tab the view opened on').toBe('traces');

          const pinned = await logs.readPinnedChipIds('traces');
          expect(pinned, 'the Traces pinned set was stored').not.toBeNull();
          expect(pinned, 'and does not carry the orphans chip').not.toContain(ORPHANS_CHIP_ID);
          expect(
            await logs.readRenderedChipIds(),
            'no chip on the Traces bar is the orphans one',
          ).not.toContain(ORPHANS_CHIP_ID);
          await expect(
            logs.filterChip(ORPHANS_CHIP_ID),
            'and it renders nowhere on the Traces tab',
          ).toHaveCount(0);
        });
      },
    );
  },
);
