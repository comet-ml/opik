import { test, expect } from '@e2e/fixtures';
import { LogsPage } from '@e2e/pom/logs.page';

/**
 * A filter-chip default added AFTER a user's pin list was saved gets pinned
 * once, and stays unpinned if they unpin it (OPIK-8513, opik#9941).
 *
 * A saved pin list replaces the defaults wholesale, so before 9941 a default
 * introduced later could never appear for anyone who had ever pinned or
 * unpinned a chip — the filter simply was not there and there was no way to
 * find it. 9941's fix merges the missing defaults in once and records which
 * defaults have been offered in a new `chips:seenDefaultPinned:<tableId>` key,
 * so a default the user then unpins is not re-added on the next load.
 *
 * WHY THIS NEEDS A SEEDED PROFILE. The defect is invisible to any session that
 * starts with empty localStorage, which is every CI run and every fresh
 * Playwright profile: with nothing stored, `storedPinnedIds` falls back to the
 * defaults and the merge is a no-op. The precondition — a pin list saved
 * before `orphans` became a default, and no record of the defaults having been
 * offered — therefore has to be written directly. 9941's only other coverage
 * is six Vitest cases in `useFilterChips.test.ts`; no spec in the estate reads
 * either chips key.
 *
 * THE CONTROL IS THE POINT. "The default got pinned" and "defaults always win"
 * produce the identical first observation, and only the second is a bug. So
 * every state below is asserted against its own counterpart:
 *
 *   seen absent  + pins without orphans -> orphans is pinned, seen is recorded
 *   seen records orphans + pins without -> orphans is NOT pinned
 *
 * Without the second, the first is satisfied by a build that ignores the saved
 * list entirely — which is the pre-9941 behaviour in reverse and just as wrong.
 *
 * Driven on the SPANS table because `orphans` ("Orphans (Missing trace)") is a
 * spans-only default and is the real default 9941 was fixing for. Nothing here
 * depends on a span existing: the chip bar's pins are a client-side concern, so
 * the project is left empty on purpose and the spec stays deterministic.
 */

/**
 * `LOGS_DEFAULT_PINNED_CHIPS[spans]`, in the order
 * `apps/opik-frontend/src/v2/pages/LogsPage/TracesSpansTab/constants.ts`
 * declares it.
 *
 * Pinned here rather than read from the page because it is the input to the
 * merge under test: the spec has to be able to say "this list minus one entry"
 * and then assert the missing entry came back. If the product's default set
 * changes, this list is what should be updated — and the assertion on
 * `seenDefaultPinned` below is what will say so.
 */
const SPANS_DEFAULT_PINS = ['type', 'tags', 'with_errors', 'orphans', 'metadata'];
/** The default this spec removes from the saved list and watches return. */
const LATE_DEFAULT = 'orphans';
/** Its label in the "All filters" manager. */
const LATE_DEFAULT_LABEL = 'Orphans (Missing trace)';
/** The saved pin list of a user who pinned chips before `orphans` was a default. */
const SAVED_PINS_WITHOUT_LATE_DEFAULT = SPANS_DEFAULT_PINS.filter(
  (id) => id !== LATE_DEFAULT,
);

test.describe(
  'Logs filter chips — a default added after the pins were saved',
  { tag: ['@t2-cuj', '@area:traces'] },
  () => {
    test(
      'a late default is pinned once for a saved pin list, and stays unpinned once it has been offered',
      { tag: ['@cap:traces.filter-persistence'] },
      async ({ project, page }) => {
        const logs = new LogsPage(page);

        await test.step('Open the Spans view once, so there is a document on the app’s origin to seed storage through', async () => {
          await logs.gotoSpans(project.id, { size: 25 });
          await expect(
            logs.filterChipManagerTrigger,
            'the chip bar renders on the Spans view',
          ).toBeVisible({ timeout: 60_000 });
          expect(await logs.activeLogsTab(), 'the Spans table is the one on screen').toBe(
            'spans',
          );
        });

        await test.step('This first visit really did record the defaults, so the seeded state below is a change and not the status quo', async () => {
          // The guard that stops the whole spec from being able to pass
          // vacuously. If the app did not write these keys at all, every
          // assertion below would be about localStorage values this test wrote
          // and nothing would be about the product.
          await expect
            .poll(() => logs.readSeenDefaultPinnedChips('spans'), {
              message: 'the app to record which defaults it has offered',
              timeout: 30_000,
            })
            .toEqual(SPANS_DEFAULT_PINS);
          expect(
            await logs.readPinnedChipIds('spans'),
            'a first visit stores the defaults as the pin list',
          ).toEqual(SPANS_DEFAULT_PINS);
        });

        await test.step('Seed the profile of a user who saved pins before the late default existed', async () => {
          await logs.seedChipPinStorage('spans', {
            pinned: SAVED_PINS_WITHOUT_LATE_DEFAULT,
            // Removed, not emptied: "this user has never been offered any
            // default" is the pre-9941 state, and an empty array would be a
            // write the hook treats the same way but which no real profile has.
            seenDefaultPinned: null,
          });
          await page.reload();
          await expect(logs.filterChipManagerTrigger, 'the chip bar renders').toBeVisible({
            timeout: 60_000,
          });
        });

        await test.step('The late default is merged into the saved list, shown, and recorded as offered', async () => {
          await expect(
            logs.filterChip(LATE_DEFAULT),
            `"${LATE_DEFAULT_LABEL}" is pinned to the bar even though the saved list never mentioned it — the whole subject of 9941`,
          ).toHaveCount(1);

          await expect
            .poll(() => logs.readPinnedChipIds('spans'), {
              message: 'the merged default to be written back to the saved pin list',
              timeout: 30_000,
            })
            .toEqual([...SAVED_PINS_WITHOUT_LATE_DEFAULT, LATE_DEFAULT]);

          // Asserted as the whole set, not just that it contains `orphans`: the
          // record is what stops the merge happening twice, so a key that
          // recorded only the one default just added would re-offer every other
          // default on the next change to the default set.
          expect(
            await logs.readSeenDefaultPinnedChips('spans'),
            'every default is recorded as offered, not only the one just merged in',
          ).toEqual(SPANS_DEFAULT_PINS);
        });

        await test.step('Unpinning the merged default sticks across a reload', async () => {
          await logs.unpinFilterChip(LATE_DEFAULT_LABEL);
          await expect
            .poll(() => logs.readPinnedChipIds('spans'), {
              message: 'the unpin to be written to the saved pin list',
              timeout: 30_000,
            })
            .toEqual(SAVED_PINS_WITHOUT_LATE_DEFAULT);

          await page.reload();
          await expect(logs.filterChipManagerTrigger, 'the chip bar renders').toBeVisible({
            timeout: 60_000,
          });

          await expect(
            logs.filterChip(LATE_DEFAULT),
            `"${LATE_DEFAULT_LABEL}" must stay unpinned — a default that comes back after being removed is the pre-9941 behaviour in reverse`,
          ).toHaveCount(0);
          expect(
            await logs.readPinnedChipIds('spans'),
            'the saved pin list still excludes the unpinned default after a reload',
          ).toEqual(SAVED_PINS_WITHOUT_LATE_DEFAULT);
          expect(
            await logs.readSeenDefaultPinnedChips('spans'),
            'unpinning a default does not un-record it as offered — that record is what makes the unpin stick',
          ).toEqual(SPANS_DEFAULT_PINS);
        });

        await test.step('Control: with the default already recorded as offered, a saved list without it is left alone', async () => {
          // The same storage state as above, written from scratch rather than
          // arrived at by unpinning. Without this, "the default got pinned" in
          // the earlier step cannot be told apart from "defaults always win" —
          // this is the half that says the recorded-offer key is what decides.
          await logs.seedChipPinStorage('spans', {
            pinned: SAVED_PINS_WITHOUT_LATE_DEFAULT,
            seenDefaultPinned: SPANS_DEFAULT_PINS,
          });
          await page.reload();
          await expect(logs.filterChipManagerTrigger, 'the chip bar renders').toBeVisible({
            timeout: 60_000,
          });

          await expect(
            logs.filterChip(LATE_DEFAULT),
            `"${LATE_DEFAULT_LABEL}" is already recorded as offered, so it must NOT be re-pinned`,
          ).toHaveCount(0);
          expect(
            await logs.readPinnedChipIds('spans'),
            'the saved pin list is untouched when every default has already been offered',
          ).toEqual(SAVED_PINS_WITHOUT_LATE_DEFAULT);
        });

        await test.step('A malformed recorded-offer value is survived and rewritten as a list', async () => {
          // 9941 guards its own key with `isArray`, and this is that guard's
          // only coverage outside Vitest. A value of the wrong type is reachable
          // in practice — an older build's format, a half-written value, a hand
          // edit — and the cost of getting it wrong is the whole Logs page.
          await logs.seedChipPinStorage('spans', {
            seenDefaultPinned: 'not-an-array',
          });
          await page.reload();

          await expect(
            logs.appFailurePanel,
            'a malformed recorded-offer value must not take the Logs page down to the error boundary',
          ).toHaveCount(0);
          await expect(
            logs.filterChipManagerTrigger,
            'the chip bar still renders over a malformed recorded-offer value',
          ).toBeVisible({ timeout: 60_000 });

          await expect
            .poll(() => logs.readSeenDefaultPinnedChips('spans'), {
              message: 'the malformed value to be rewritten as the list of offered defaults',
              timeout: 30_000,
            })
            .toEqual(SPANS_DEFAULT_PINS);
        });
      },
    );
  },
);
