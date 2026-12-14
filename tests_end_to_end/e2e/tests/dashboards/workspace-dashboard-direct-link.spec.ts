import { test, expect } from '@e2e/fixtures';
import { DashboardsPage } from '@e2e/pom/dashboards.page';
import { SidebarNav } from '@e2e/pom/sidebar.page';

/**
 * A workspace dashboard opened by its own link, `/$workspaceName/dashboards/
 * $dashboardId` (opik#10257, OPIK-9552).
 *
 * `DashboardPage.tsx` was reworked in this release and no spec in the estate
 * had ever visited that route; the taxonomy names both halves of this as
 * uncovered in its own notes — "opening a workspace dashboard through
 * /dashboards/$dashboardId" and "Workspace dashboard pins are uncovered".
 *
 * ## Why two dashboards and both pills
 *
 * The claim is that the pill on the page reflects the STORED pin state, and a
 * single dashboard can only ever show one pill — so "the pill reads Unpin"
 * would hold just as well for a pill hard-wired to one label. One dashboard is
 * pinned from the table before either is opened and the other is not, and each
 * is then opened by its own URL in turn, so the two pills have to disagree.
 *
 * ## Why the workspace pin key matters
 *
 * `usePinnedEntities` joins `["pins", entityType, workspaceName, projectId]`
 * and drops the falsy tail, so a workspace dashboard's pins live under
 * `pins:dashboards:<workspace>` with no project segment — a different key from
 * the project list's, and the one a workspace-scoped pin regression would write
 * to the wrong half of. The spec reads it directly for that reason, rather than
 * inferring the stored state from the pill it is trying to check.
 */
test.describe(
  'Workspace dashboards — opened by link',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test.slow();

    test(
      'a workspace dashboard opened by its link shows the stored pin state, and pinning from it reaches the sidebar',
      {
        tag: [
          '@cap:dashboards.pin-dashboard',
          // The route itself is the other half of the subject, not setup: no
          // spec had ever visited `/dashboards/$dashboardId` for a WORKSPACE
          // dashboard, and the heading assertion below is what says the route
          // resolved the id it was given rather than falling through to the
          // list. `open-dashboard` named exactly that as uncovered, so without
          // the tag the work is invisible to the coverage map.
          '@cap:dashboards.open-dashboard',
        ],
      },
      async ({ pinnableWorkspaceDashboards, testNamespace, page }) => {
        const { pinned, unpinned } = pinnableWorkspaceDashboards;
        const dashboards = new DashboardsPage(page);
        const sidebar = new SidebarNav(page);

        await test.step('Pin exactly one of the two from the list', async () => {
          await dashboards.goto();
          await dashboards.waitForReady();
          // Narrowed to this run's name: the workspace is shared, and the pin
          // control is a hover-only button on a row that has to be the right
          // one.
          await dashboards.searchByName(testNamespace);
          await expect(dashboards.row(pinned.name)).toHaveCount(1);
          await expect(dashboards.row(unpinned.name)).toHaveCount(1);

          await dashboards.toggleRowPin(pinned.name, true);
          expect(
            await dashboards.storedPins(),
            'the table pin is stored under the workspace key, and only for the one row',
          ).toEqual([pinned.id]);
        });

        await test.step('Opened by its own link, the pinned one shows an Unpin pill', async () => {
          await dashboards.gotoDashboard(pinned.id);
          await dashboards.waitForDashboard(pinned.name);
          // The heading is how the route says WHICH dashboard rendered: a
          // route that resolved the wrong id, or fell through to the list,
          // never gets here.
          await expect(
            dashboards.dashboardHeading(pinned.name),
            'the route renders the dashboard under its own heading',
          ).toBeVisible();
          await expect(
            dashboards.pinToggle(true),
            'and its pill reflects the pin stored from the table',
          ).toBeVisible();
          await expect(
            dashboards.pinToggle(true),
            'which the pill also reports through aria-pressed',
          ).toHaveAttribute('aria-pressed', 'true');
          await expect(
            dashboards.pinToggle(false),
            'so the unpinned pill is not the one on screen',
          ).toHaveCount(0);
        });

        await test.step('Opened the same way, the unpinned one shows a Pin pill', async () => {
          await dashboards.gotoDashboard(unpinned.id);
          await dashboards.waitForDashboard(unpinned.name);
          await expect(
            dashboards.pinToggle(false),
            'the dashboard nobody pinned offers to pin',
          ).toBeVisible();
          await expect(dashboards.pinToggle(false)).toHaveAttribute('aria-pressed', 'false');
          await expect(
            dashboards.pinToggle(true),
            'and does not claim to be pinned',
          ).toHaveCount(0);
        });

        await test.step('Pinning from the page flips the pill and reaches the sidebar', async () => {
          await dashboards.pinToggle(false).click();
          await expect(
            dashboards.pinToggle(true),
            'the pill flips to Unpin without a reload',
          ).toBeVisible();
          expect(
            (await dashboards.storedPins()).sort(),
            'both dashboards are now pinned under the workspace key',
          ).toEqual([pinned.id, unpinned.id].sort());

          // The workspace dashboard route starts the sidebar COLLAPSED, and a
          // collapsed sidebar strips the accessible name off every pinned link
          // — so without expanding it first, a pin that is perfectly in place
          // reads as a missing sidebar entry.
          await dashboards.expandSidebar();
          await expect(
            sidebar.link(unpinned.name),
            'the pin made from the dashboard page reaches the sidebar',
          ).toBeVisible();
          await expect(
            sidebar.link(pinned.name),
            'and the pin made from the table is still there beside it',
          ).toBeVisible();
        });
      },
    );
  },
);
