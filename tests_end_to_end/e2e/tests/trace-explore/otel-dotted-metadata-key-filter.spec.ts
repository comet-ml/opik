import { test, expect } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { BackendFilter } from '@e2e/core/backend';

/**
 * The Logs quick filter on a metadata key containing a DOT (opik#9949).
 *
 * Opik's metadata filters address a key as a JSON path, so a key whose own name
 * contains a dot is ambiguous: `service.name` as a path means "the `name` field
 * of the `service` object", which is not the flat key the span actually
 * carries. `buildJSONPath` resolves it by BRACKET-QUOTING any key that holds
 * path syntax, so the chip receives `["service.name"]` and the filter resolves.
 *
 * That quoting is the single thing that makes every dotted key #9949 adds
 * filterable, and nothing in the estate asserts it. `span-quick-filter-routing.
 * spec.ts` is the only spec that drives this gesture at all and it uses FLAT
 * keys only (`component`, `tenant`, `provider`), so it stays green on a build
 * that stopped quoting. The regression is also the quiet kind: the chip would
 * read back exactly as the user asked, and the table would come back EMPTY
 * rather than erroring — which looks like "no spans match" and not like a bug.
 *
 * Before #9949 a dotted metadata key was rare (`gen_ai.operation.name` was
 * about the only one a user met). After it, `service.name`, `service.version`,
 * `otel.scope.name`, `otel.scope.version` and `deployment.environment.name`
 * appear on EVERY OTLP-ingested span, each with a filter icon beside it — so
 * this path goes from an edge case to the common one.
 *
 * Two controls make the assertion discriminate, and both are on the same spans
 * through the same chip:
 *
 *  - a FLAT key, `integration`, differing from `service.name` in nothing but
 *    the dot. Without it an empty filtered table says only "the filter matched
 *    nothing" and not "the dot is why".
 *  - the OVERRIDING span, which carries the same dotted KEY with a different
 *    VALUE. It must be excluded, which is what says the filter discriminates on
 *    the value rather than merely resolving the key.
 *
 * DELIBERATELY NOT ASSERTED: the hand-typed spelling. Typing `service.name`
 * into the Metadata chip — which is how the panel spells it on screen, so it is
 * what a user pastes — returns nothing, at the UI and at the API alike (0 rows
 * against 2 for the bracket-quoted form, reproduced on this build).
 * `JsonPathUtils.toAnalyticsDbJsonPath` renders every dot-separated key as a
 * nested path, and `JsonPathUtils` is not in #9949's diff — flat dotted keys
 * predate it — so this is a pre-existing backend limitation that #9949 makes
 * common, not a regression it caused. Asserting the correct behaviour would
 * fail for a reason this PR did not introduce; asserting the current behaviour
 * would pin a defect that either candidate fix (quote in `getKey`, or fall back
 * to bracket notation when the dotted path misses) would then break. It is
 * reported for a human decision instead.
 */
test.describe('Logs quick filter — a dotted metadata key', { tag: ['@t2-cuj', '@area:traces'] }, () => {
  const METADATA = 'Metadata';

  test(
    'A dotted metadata key is bracket-quoted into the filter and narrows the Spans table to the spans that carry it',
    { tag: ['@cap:traces.metadata-dotted-key-filter'] },
    async ({ otelResourceMetadataSpans: seed, project, backendClient, page }) => {
      const dottedKey = seed.overriddenKey;
      const dottedValue = String(seed.resourceMetadata[dottedKey]);

      // The two spans that carry the RESOURCE value, and the one that overrides
      // it. Resolved to ids up front: every assertion below is an exact id set,
      // because a row count is the one thing the right and the wrong answer can
      // share.
      const { expectedIds, overriderId, allIds } = await test.step(
        'Read the exported spans back and resolve the expected id partition',
        async () => {
          const stored = await backendClient.listTrackedSpans({ projectId: project.id });
          expect(
            stored.map((span) => span.name).sort(),
            'the project holds exactly the three exported spans',
          ).toEqual([...seed.spanNames].sort());

          const byName = new Map(stored.map((span) => [span.name, span]));
          const carriers = [seed.rootSpanName, seed.siblingSpanName].map((name) => {
            const span = byName.get(name);
            expect(span, `span '${name}' reached the backend`).toBeDefined();
            // The precondition the whole test rests on: these two really do
            // carry the dotted key with the resource value. A fixture that had
            // silently failed to copy it would make the filtered table empty
            // for a reason that has nothing to do with the dot.
            expect(span!.metadata?.[dottedKey], `${name} carries the dotted key`).toBe(
              dottedValue,
            );
            return span!.id;
          });

          const overrider = byName.get(seed.overridingSpanName);
          expect(overrider, 'the overriding span reached the backend').toBeDefined();
          // And the discriminator: same key, different value, so it must be
          // excluded by a filter on the value.
          expect(
            overrider!.metadata?.[dottedKey],
            'the overriding span carries the same key with a different value',
          ).not.toBe(dottedValue);

          return {
            expectedIds: carriers.sort(),
            overriderId: overrider!.id,
            allIds: stored.map((span) => span.id).sort(),
          };
        },
      );

      await test.step('The bare dotted key really does resolve to nothing, so the quoting is load-bearing', async () => {
        // The reason this spec exists, stated as a fact about the server rather
        // than as a claim in a comment: the key exactly as the panel spells it
        // matches no span, while the bracket-quoted form matches both. If a
        // build ever made the bare key work, this fails and the quoting
        // assertion below stops being the thing that matters — which is a
        // change worth noticing deliberately rather than discovering later.
        //
        // Asserted at the API, with no browser involved, so it cannot be
        // confused with anything the chip does.
        const bare = await backendClient.listSpanIds({
          projectId: project.id,
          filters: [
            { field: 'metadata', type: 'dictionary', key: dottedKey, operator: 'contains', value: dottedValue },
          ] satisfies BackendFilter[],
        });
        expect(bare, 'the bare dotted key matches no span').toEqual([]);

        const quoted = await backendClient.listSpanIds({
          projectId: project.id,
          filters: [
            {
              field: 'metadata',
              type: 'dictionary',
              key: `["${dottedKey}"]`,
              operator: 'contains',
              value: dottedValue,
            },
          ] satisfies BackendFilter[],
        });
        expect(
          [...quoted].sort(),
          'the bracket-quoted key matches exactly the two carriers',
        ).toEqual(expectedIds);
      });

      const logs = new LogsPage(page);
      const panel = await test.step('Open the trace and select the sibling span', async () => {
        await logs.goto(project.id);
        await logs.waitForReady();
        expect(await logs.activeLogsTab(), 'the tab the view opened on').toBe('traces');

        const opened = await logs.openTraceById(seed.traceId);
        await opened.waitForFullyLoaded();
        // The children only: the trace takes its name from its root span, so
        // the root's name legitimately resolves to two tree nodes — the trace
        // and the span — and both the wait and the click address a node by
        // name. The SIBLING is selected for the same reason: it carries the
        // resource value for the dotted key exactly as the root does, so it is
        // an equivalent subject with an unambiguous handle.
        await opened.waitForSpanTreeNodes([seed.siblingSpanName, seed.overridingSpanName]);
        await opened.selectSpan(seed.siblingSpanName);
        // A span must be SELECTED, not the trace: `useLogsQuickAttributeFilter`
        // routes the filter to the Spans table only when the `span` param is
        // non-empty, so an empty one here would silently make this a test about
        // the Traces table instead.
        await expect
          .poll(() => new URL(page.url()).searchParams.get('span'), {
            message: 'a span must be selected for the filter to route to the Spans table',
          })
          .not.toBe('');
        await opened.openDetailsTab();
        return opened;
      });

      await test.step('The dotted attribute line offers a quick filter at all', async () => {
        // Absent entirely when an attribute cannot be filtered, so this is a
        // real assertion and not just a handle: a resolver that refused dotted
        // keys outright would render no icon, which is a different failure from
        // one that renders an icon writing an unusable filter.
        await expect(
          panel.attributeLine(METADATA, dottedKey),
          `the ${dottedKey} line is rendered`,
        ).toHaveCount(1);
        await expect(
          panel.quickFilterButton(METADATA, dottedKey),
          `the quick-filter icon on the dotted ${dottedKey} attribute`,
        ).toHaveAttribute('aria-label', 'Filter in Spans table');
      });

      await test.step('Clicking it writes a BRACKET-QUOTED key to the Spans filter', async () => {
        await panel.applyQuickFilter(METADATA, dottedKey);

        const spanFilters = await logs.waitForUrlFilters('spans', (f) => f.length === 1);
        // The exact wire shape, and the `key` is the whole point: a build that
        // wrote the bare `service.name` here would produce a chip reading
        // exactly what the user asked for and a table with no rows.
        expect(spanFilters[0], 'the filter the Spans table received').toMatchObject({
          field: 'metadata',
          type: 'dictionary',
          key: `["${dottedKey}"]`,
          operator: 'contains',
          value: dottedValue,
        });
        expect(await logs.activeLogsTab(), 'the view flipped to Spans').toBe('spans');
      });

      await test.step('The filtered Spans table holds exactly the two spans that carry the value', async () => {
        await panel.close();
        // The whole table, not "mine is in it". A filter that leaked would
        // still show both carriers; the overriding span's exclusion is what
        // says the filter discriminated on the value, and the id set is what
        // says it did not also admit something else.
        // Settle the row COUNT before reading ids, through
        // `waitForSpanRowCount`. The Spans listing is rate limited per
        // workspace, and a read shed with a 429 leaves this table painted empty
        // with nothing to refetch it — the shape this step failed in on staging
        // for 2.4.5 under two workers, where `readRowIdsOnPage` waited out its
        // budget on a table that had already settled on nothing. The helper
        // reloads ONLY on an empty table (the filter lives in the URL, so the
        // reload re-issues the same filtered read) and rethrows at once on a
        // wrong non-zero count, which is what the id set below asserts.
        await logs.waitForSpanRowCount(expectedIds.length, {
          message: 'the filtered table has settled on its two rows before their ids are read',
        });
        await expect(logs.spanRow(overriderId), 'the overriding span is excluded').toHaveCount(0);
        // Sorted on both sides. The claim is WHICH rows the filter admitted,
        // not the order the table draws them in — that is the Spans table's own
        // start-time sort, which this spec neither sets nor asserts. Sorting
        // costs nothing here because the comparison is still exhaustive: an
        // extra row, a missing row and a wrong row all still fail.
        expect(
          (await logs.readRowIdsOnPage()).sort(),
          'every row the filtered table holds',
        ).toEqual(expectedIds);
      });

      await test.step('Clear the dotted filter, so the control below stands alone', async () => {
        // Cleared through the bar's own "Clear all" rather than by
        // re-navigating: the Logs view persists its filters per project in
        // localStorage and restores them on a bare URL
        // (`traces.filter-persistence`), so a fresh `goto` would bring the
        // dotted filter straight back and the control would be reading a table
        // narrowed by both.
        await logs.clearAllFilters();
        await expect
          .poll(async () => (await logs.readUrlFilters('spans')) ?? [], {
            message: 'the Spans filters are gone from the URL',
          })
          .toEqual([]);
      });

      await test.step('The same gesture on a FLAT key holds all three rows', async () => {
        // The control, and the reason an empty table above would have meant
        // "the dot" rather than "the chip". `integration` is a key the same
        // spans already carried before #9949, filtered through the identical
        // widget, differing from the dotted key in nothing but the dot — and it
        // is on every span of the export, so its answer is the whole project.
        const opened = await logs.openTraceById(seed.traceId);
        await opened.waitForFullyLoaded();
        await opened.waitForSpanTreeNodes([seed.siblingSpanName, seed.overridingSpanName]);
        await opened.selectSpan(seed.siblingSpanName);
        await opened.openDetailsTab();

        await expect(
          opened.quickFilterButton(METADATA, seed.flatMetadataKey),
          `the quick-filter icon on the flat ${seed.flatMetadataKey} attribute`,
        ).toHaveCount(1);
        await opened.applyQuickFilter(METADATA, seed.flatMetadataKey);

        const spanFilters = await logs.waitForUrlFilters(
          'spans',
          (f) => f.length === 1 && f[0].key === seed.flatMetadataKey,
        );
        // Unquoted, which is the other half of the claim: the quoting is
        // applied to the keys that need it and not to every key.
        expect(spanFilters[0], 'a flat key is sent bare').toMatchObject({
          field: 'metadata',
          type: 'dictionary',
          key: seed.flatMetadataKey,
          operator: 'contains',
          value: seed.flatMetadataValue,
        });

        await opened.close();
        // Settled before the ids are read, for the reason the dotted step
        // above gives: a shed Spans read paints this table empty and nothing
        // refetches it.
        await logs.waitForSpanRowCount(allIds.length, {
          message: 'the filtered table has settled on every span of the export',
        });
        expect(
          (await logs.readRowIdsOnPage()).sort(),
          'the flat key holds every span of the export',
        ).toEqual(allIds);
      });
    },
  );
});
