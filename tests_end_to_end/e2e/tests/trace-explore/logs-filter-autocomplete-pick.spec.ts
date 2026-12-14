import {
  test,
  expect,
  ERROR_ALPHA,
  ERROR_BETA,
  META_VALUE,
  META_ZEBRA,
  META_ZENITH,
  META_ZONE,
  TAG_ZEBRA,
  TAG_ZENITH,
} from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';
import type { LogsUrlFilter } from '@e2e/pom/logs.page';

/**
 * Typing into a Logs filter-chip autocomplete and PICKING a suggestion files
 * the picked value, not the fragment that was typed to find it.
 *
 * WHAT THIS DOES AND DOES NOT COVER — read this before retagging it. The 2.4.14
 * release coverage report routed manual item 4 here, on the grounds that
 * opik#10202 rewired `shared/Autocomplete/Autocomplete.tsx` (it moved cmdk's
 * `value` binding onto the inner input and made the debounced `onValueChange`
 * cancel on pick) and that "the Logs filter-chip path" is one of its consumers.
 * That last part is not so: the Logs chips render
 * `shared/filter-chips/chips/QueryBuilderChip/cells/AutocompleteCell`, a
 * separate cmdk component that 10202 did not touch — its FE diff outside Cost
 * center is `Autocomplete.tsx`, `ColumnsButton.tsx`, `CostBreakdown/format.ts`
 * and `CostBreakdown/PriceTypeBadge.tsx`. `shared/Autocomplete`'s own reachable
 * consumers are the dashboard widget filter sections, the prompt-versions
 * metadata autocomplete and the Cost center drawer, and none of those was
 * explored for this release.
 *
 * So this spec is NOT evidence about 10202. It covers what the release pass
 * actually verified on staging, and it closes a real hole of its own: nothing
 * in the estate types into a filter-chip autocomplete and clicks a suggestion.
 * `trace-filters.spec.ts` and `logs-filter-persistence.spec.ts` both apply
 * filter values with `fill()`, which sets the input in one shot and never
 * reaches the suggestion list — so the commit-on-pick path, and the
 * `pickedRef` guard in `AutocompleteCell` that stops the stale draft its blur
 * closure still holds from overwriting the pick, are untested.
 *
 * The failure mode is silent, which is why this asserts two independent
 * consequences of every pick. The fragment typed to reach each suggestion is
 * ALSO a valid `contains` filter, and a deliberately different one:
 *
 *   Metadata   "cujze"    is no key at all      -> 0 rows, where cujzenith gives 3
 *   Tags       "cujtagze" matches both tags     -> 5 rows, where cujtagzenith gives 3
 *   Error type "Cuj"      matches both types    -> 3 rows, where CujAlphaError gives 2
 *
 * A build that filed the fragment would therefore show a plausible table of the
 * wrong rows. Asserting the URL alone would catch it; asserting the row count
 * alone would catch it; this asserts both, so neither a URL written correctly
 * and ignored nor a table filtered by something else can pass.
 */

/** The one filter the URL carries for `field`, asserted to be the only one. */
function soleFilter(filters: LogsUrlFilter[], field: string): LogsUrlFilter {
  const matching = filters.filter((f) => f.field === field);
  expect(
    matching,
    `the URL carries exactly one ${field} filter — a second one would mean the ` +
      'chip appended a row rather than replacing the value it was editing',
  ).toHaveLength(1);
  return matching[0];
}

test.describe(
  'Logs filter chips — typing into an autocomplete and picking a suggestion',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    // Three chips, each opened, typed into and picked from, and each waiting on
    // its own options request. The Error type chip's is a 100-row trace read —
    // the release exploration's first pass at it read zero suggestions purely
    // because it had not waited long enough — so on a loaded shared workspace
    // the sum of these waits can outrun the default per-test budget.
    test.slow();

    test(
      'a picked metadata key, tag and error type each file the picked value rather than the typed fragment',
      { tag: ['@cap:traces.filter-traces'] },
      async ({ autocompleteFilterTraces, project, backendClient, page }) => {
        const seed = autocompleteFilterTraces;
        const logs = new LogsPage(page);

        await test.step('Every seeded trace is queryable before the browser is opened', async () => {
          // The suggestion lists are built from the project's own traces, so a
          // seed that had not landed yet would offer a short list and the
          // "exactly these two" assertions below would be asserting against a
          // loading state rather than against the page's behaviour.
          await expect
            .poll(
              async () =>
                (await backendClient.listTraceIds({ projectId: project.id })).length,
              {
                message: `all ${seed.traceIds.length} seeded traces to become queryable`,
                timeout: 60_000,
                intervals: [500, 1_000, 2_000],
              },
            )
            .toBe(seed.traceIds.length);
        });

        await test.step('Open the project’s Logs Traces view with the whole seed on one page', async () => {
          await logs.gotoTraces(project.id, { size: 100 });
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: 'the Traces view to report exactly the seeded traces',
              timeout: 90_000,
            })
            .toBe(seed.traceIds.length);
          expect(await logs.activeLogsTab(), 'the Traces table is the one on screen').toBe(
            'traces',
          );
        });

        await test.step('The Metadata chip suggests both keys sharing the typed prefix, and only those', async () => {
          const suggestions = await logs.suggestionsFor('metadata', 'key', 'cujze');
          // Sorted on both sides: the claim is which keys are offered, not the
          // order the paths endpoint happened to return them in. `cujzone` is
          // the discriminator — it is a seeded key that does NOT share the
          // prefix, so a list that simply offered every key would fail here.
          expect(
            [...suggestions].sort(),
            'typing a prefix narrows the key list to exactly the keys that share it',
          ).toEqual([META_ZEBRA, META_ZENITH].sort());
          expect(
            suggestions,
            `${META_ZONE} does not share the typed prefix and must not be offered`,
          ).not.toContain(META_ZONE);
        });

        await test.step('Picking a key puts the whole key in the input, not the fragment that found it', async () => {
          await logs.pickFilterChipSuggestion(META_ZENITH);
          await expect(
            logs.filterChipKeyInput(),
            'the key input holds the picked key — "cujze" surviving here is the defect this spec exists for',
          ).toHaveValue(META_ZENITH);
        });

        await test.step('The picked key, with a value, filters the table to its own traces', async () => {
          await logs.filterChipValueInput().fill(META_VALUE);

          // The URL is awaited BEFORE the popover is dismissed, not after. The
          // value cell is a `DebounceInput` whose 300ms commit is flushed on
          // blur but CANCELLED by its own unmount, and Escape closing the
          // popover races those two — so a spec that pressed Escape first would
          // intermittently throw the value away and then wait for a filter that
          // was never written. Dismissing afterwards still asserts that Escape
          // closes the chip, which is the part a user cares about.
          const filters = await logs.waitForUrlFilters('traces', (fs) =>
            fs.some((f) => f.field === 'metadata'),
          );
          await logs.closeFilterChip();

          const metadata = soleFilter(filters, 'metadata');
          expect(metadata.key, 'the URL filter names the picked key').toBe(META_ZENITH);
          expect(metadata.value, 'the URL filter carries the value that was typed in').toBe(
            META_VALUE,
          );

          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: `the table to show the ${seed.expected.metadataZenith} traces carrying ${META_ZENITH}`,
              timeout: 60_000,
            })
            .toBe(seed.expected.metadataZenith);
        });

        await test.step('Clear the metadata filter so the next chip is read against the whole population', async () => {
          // Not cosmetic: the Tags suggestions and the row count below are both
          // read against the project, and a metadata filter left applied would
          // make "3 rows" ambiguous between the tag and the leftover key.
          await logs.clearAllFilters();
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: 'the table to return to the full population',
              timeout: 60_000,
            })
            .toBe(seed.traceIds.length);
        });

        await test.step('The Tags chip suggests both tags sharing the typed prefix, and picking one files that tag', async () => {
          const suggestions = await logs.suggestionsFor('tags', 'value', 'cujtagze');
          expect(
            [...suggestions].sort(),
            'the tag list narrows to exactly the tags sharing the typed prefix',
          ).toEqual([TAG_ZEBRA, TAG_ZENITH].sort());

          await logs.pickFilterChipSuggestion(TAG_ZENITH);
          await expect(
            logs.filterChipValueInput(),
            'the value input holds the picked tag, not the fragment',
          ).toHaveValue(TAG_ZENITH);
          const filters = await logs.waitForUrlFilters('traces', (fs) =>
            fs.some((f) => f.field === 'tags'),
          );
          await logs.closeFilterChip();
          expect(
            soleFilter(filters, 'tags').value,
            'the URL filter carries the picked tag — "cujtagze" here would be the typed fragment filed as the filter',
          ).toBe(TAG_ZENITH);

          // The second, independent consequence. "cujtagze" is contained by
          // BOTH seeded tags, so a fragment filed as the filter would show
          // every tagged trace instead of this tag's three.
          expect(
            seed.expected.tagFragment,
            'the fragment and the pick must select different numbers of rows, or this count proves nothing',
          ).not.toBe(seed.expected.tagZenith);
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: `the table to show the ${seed.expected.tagZenith} traces tagged ${TAG_ZENITH}`,
              timeout: 60_000,
            })
            .toBe(seed.expected.tagZenith);
        });

        await test.step('Clear the tag filter', async () => {
          await logs.clearAllFilters();
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: 'the table to return to the full population',
              timeout: 60_000,
            })
            .toBe(seed.traceIds.length);
        });

        await test.step('The Error type chip, pinned from All filters, offers its error types and files the picked one', async () => {
          // Error type is not a default-pinned chip, so reaching it at all goes
          // through the manager — which is also the only route a user has.
          await logs.pinFilterChip('Error type');
          expect(
            await logs.readPinnedChipIds('traces'),
            'pinning the chip records it in the stored pin list',
          ).toContain('error_type');

          // `alreadyOpen`: pinning from the manager has already opened the chip,
          // and clicking its trigger again is a fight — see
          // `waitForFilterChipOpen` for what that looks like when it loses.
          const suggestions = await logs.suggestionsFor('error_type', 'value', 'Cuj', {
            alreadyOpen: true,
          });
          // Both seeded types share this prefix, so the list is not narrowed by
          // it — which is the point: the fragment is a perfectly valid
          // `contains` filter here, and the ONLY thing separating it from the
          // pick is which of them the chip files.
          expect(
            [...suggestions].sort(),
            'the error-type list offers the project’s own exception types',
          ).toEqual([ERROR_ALPHA, ERROR_BETA].sort());

          await logs.pickFilterChipSuggestion(ERROR_ALPHA);
          await expect(
            logs.filterChipValueInput(),
            'the value input holds the picked error type, not the fragment',
          ).toHaveValue(ERROR_ALPHA);
          const filters = await logs.waitForUrlFilters('traces', (fs) =>
            fs.some((f) => f.field === 'error_type'),
          );
          await logs.closeFilterChip();
          expect(
            soleFilter(filters, 'error_type').value,
            'the URL filter carries the picked error type — "Cuj" here would be the typed fragment filed as the filter',
          ).toBe(ERROR_ALPHA);

          expect(
            seed.expected.errorFragment,
            'the fragment and the pick must select different numbers of rows, or this count proves nothing',
          ).not.toBe(seed.expected.errorAlpha);
          await expect
            .poll(() => logs.readPaginationTotal(), {
              message: `the table to show the ${seed.expected.errorAlpha} traces that failed with ${ERROR_ALPHA}`,
              timeout: 60_000,
            })
            .toBe(seed.expected.errorAlpha);
        });
      },
    );
  },
);
