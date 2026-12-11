import { test, expect, BULK_DELETE_SEED_COUNT, BULK_DELETE_SELECTED_COUNT } from '@e2e/fixtures';
import { DashboardsPage } from '@e2e/pom/dashboards.page';
import {
  ProjectDashboardsPage,
  DEFAULT_PROJECT_VIEW_NAME,
} from '@e2e/pom/project-dashboards.page';
import { SidebarNav } from '@e2e/pom/sidebar.page';
import { loadEnvConfig } from '@e2e/config/env.config';

/**
 * Bulk delete from the dashboards list, on BOTH collections (opik#10257,
 * OPIK-9552).
 *
 * `DashboardsActionsPanel` is the toolbar control the redesign introduced, and
 * its only test — `useDeleteDashboards.test.tsx` — passes a SINGLE id (`["d1"]`)
 * and asserts only that the right batch endpoint is hit per scope. So the
 * multi-id case a user actually reaches is unexercised, on an action that is
 * destructive and irreversible, and the taxonomy records exactly that gap:
 * "bulk delete and workspace dashboards are uncovered".
 *
 * ## What each test asserts, and why that shape
 *
 * Four dashboards are seeded and three deleted, so the question is never "did
 * something get deleted" but "did exactly the selection get deleted":
 *
 * - every selected row is gone from the table AND from the server's own read;
 * - the unselected one survives in both — the bystander, without which "the
 *   three rows disappeared" would be satisfied just as well by a batch delete
 *   that took the whole collection;
 * - the collection's `total` is asserted, not just the rows, because a leak
 *   shows up in the envelope: a delete that removed the right three and also
 *   something outside the selection is invisible to any per-row check.
 *
 * And because the sidebar's pin list is browser state rather than server state,
 * each test pins one doomed dashboard and one survivor before deleting:
 * forgetting a deleted dashboard's pin and keeping the survivor's are two
 * different failures, and a test that pinned only one could not tell them
 * apart.
 *
 * ## Two tests, not one
 *
 * The two scopes post to different endpoints
 * (`/v1/private/dashboards/delete-batch` against
 * `/v1/private/insights-views/delete-batch`) off one shared component, and
 * their pin lists live under different localStorage keys
 * (`pins:dashboards:<ws>` against `pins:dashboards:<ws>:<projectId>`). Either
 * can break while the other works, so they fail separately.
 */
test.describe(
  'Dashboards — bulk delete',
  { tag: ['@t2-cuj', '@area:dashboards'] },
  () => {
    test.slow();

    test(
      'bulk delete on the workspace list removes exactly the selected dashboards and forgets only their pins',
      { tag: ['@cap:dashboards.delete-dashboard'] },
      async ({ bulkDeleteDashboards, backendClient, testNamespace, page }) => {
        const { all, doomed, survivor } = bulkDeleteDashboards;
        const dashboards = new DashboardsPage(page);
        const sidebar = new SidebarNav(page);
        const pinnedDoomed = doomed[0];

        await dashboards.goto();
        await dashboards.waitForReady();

        await test.step("The run's four dashboards are all listed", async () => {
          // Narrowed to this run's name so the assertions below are about a
          // closed set: the workspace is shared and its unfiltered list is
          // whatever every other run left behind.
          await dashboards.searchByName(testNamespace);
          for (const dashboard of all) {
            await expect(
              dashboards.row(dashboard.name),
              `"${dashboard.name}" is listed before anything is deleted`,
            ).toHaveCount(1);
          }
          await expect(
            page.locator('tr[data-row-id]'),
            'and the narrowed list holds nothing else',
          ).toHaveCount(BULK_DELETE_SEED_COUNT);
        });

        await test.step('Pin one dashboard that will be deleted and one that will not', async () => {
          await dashboards.expandSidebar();
          await dashboards.toggleRowPin(pinnedDoomed.name, true);
          await dashboards.toggleRowPin(survivor.name, true);
          expect(
            await dashboards.storedPins(),
            'both pins are stored under the workspace key before the delete',
          ).toEqual(expect.arrayContaining([pinnedDoomed.id, survivor.id]));
          await expect(sidebar.link(survivor.name), 'the survivor is in the sidebar').toBeVisible();
          await expect(
            sidebar.link(pinnedDoomed.name),
            'and so is the one about to be deleted',
          ).toBeVisible();
        });

        await test.step(`Select ${BULK_DELETE_SELECTED_COUNT} of the ${BULK_DELETE_SEED_COUNT} and delete them`, async () => {
          await expect(
            dashboards.bulkDeleteControl,
            'the bulk-delete control is disabled while nothing is selected',
          ).toBeDisabled();
          await dashboards.selectRows(doomed.map((dashboard) => dashboard.name));
          await dashboards.bulkDeleteSelected();
        });

        await test.step('Exactly the selected rows are gone from the table', async () => {
          for (const dashboard of doomed) {
            await expect(
              dashboards.row(dashboard.name),
              `"${dashboard.name}" was selected, so its row is gone`,
            ).toHaveCount(0);
          }
          await expect(
            dashboards.row(survivor.name),
            'the unselected dashboard is still listed',
          ).toHaveCount(1);
          await expect(
            page.locator('tr[data-row-id]'),
            'and it is the only row left under this run\'s name',
          ).toHaveCount(BULK_DELETE_SEED_COUNT - BULK_DELETE_SELECTED_COUNT);
        });

        await test.step('And gone from the collection the server serves', async () => {
          const remaining = await backendClient.findDashboardFamilyByIds({
            collection: 'dashboards',
            name: testNamespace,
          });
          expect(remaining.status, `the list read must succeed: ${remaining.message}`).toBe(200);
          // The envelope as well as the rows: a batch that deleted something
          // outside the selection is invisible to a per-row check.
          expect(remaining.total, 'the workspace collection holds one of the four').toBe(
            BULK_DELETE_SEED_COUNT - BULK_DELETE_SELECTED_COUNT,
          );
          expect(remaining.ids, 'and it is the one nobody selected').toEqual([survivor.id]);
        });

        await test.step("The deleted dashboard's pin is forgotten and the survivor's is kept", async () => {
          // Polled: the pin list is rewritten by an effect that runs after the
          // list read discovers the id no longer resolves.
          await expect
            .poll(() => dashboards.storedPins(), {
              message: "the deleted dashboard's pin is dropped from the stored list",
            })
            .not.toContain(pinnedDoomed.id);
          expect(
            await dashboards.storedPins(),
            "and the survivor's pin is untouched",
          ).toContain(survivor.id);
          await expect(
            sidebar.link(pinnedDoomed.name),
            'its sidebar link is gone',
          ).toHaveCount(0);
          await expect(
            sidebar.link(survivor.name),
            "while the survivor's sidebar link is still there",
          ).toBeVisible();
        });
      },
    );

    test(
      "bulk delete on a project's list removes exactly the selected views and leaves the seeded Project overview",
      { tag: ['@cap:dashboards.delete-dashboard'] },
      async ({ bulkDeleteProjectViews, backendClient, page }) => {
        const { project, all, doomed, survivor } = bulkDeleteProjectViews;
        const dash = new ProjectDashboardsPage(page, project.id);
        const sidebar = new SidebarNav(page);
        const pinnedDoomed = doomed[0];
        const { workspace } = loadEnvConfig();

        // The seeded "Project overview" is this test's second bystander, and a
        // better one than any view the fixture could create: the first visit to
        // a project MINTS it, so it is a row the test never names and never
        // touches, and losing it to a batch delete would be the worst version
        // of this regression — the project's default landing dashboard gone.
        const seeded = await dash.gotoAndAwaitSeed();
        const overviewId = await test.step('The first visit seeds the Project overview', async () => {
          expect(
            seeded.defaults.map((entry) => entry.name),
            "the project's seeded default",
          ).toEqual([DEFAULT_PROJECT_VIEW_NAME]);
          return seeded.defaults[0].id;
        });

        /**
         * The ids of the views that belong to THIS project, which is not the
         * same as everything the scoped read returns: a view whose own
         * `project_id` is null comes back under every project in the workspace
         * (observed on staging), so the set is narrowed to the ones the project
         * actually owns before any closed-set claim is made about it.
         */
        const ownedViewIds = async (): Promise<string[]> =>
          (await backendClient.listInsightsViews({ projectId: project.id }))
            .filter((view) => view.projectId === project.id)
            .map((view) => view.id);

        await test.step("The project's four views and its overview are all listed", async () => {
          expect(
            (await ownedViewIds()).sort(),
            'the project owns the seed plus its overview, and nothing else',
          ).toEqual([overviewId, ...all.map((view) => view.id)].sort());
          for (const view of [...all, { name: DEFAULT_PROJECT_VIEW_NAME }]) {
            await expect(
              dash.row(view.name),
              `"${view.name}" is listed before anything is deleted`,
            ).toHaveCount(1);
          }
        });

        await test.step('Pin one view that will be deleted and one that will not', async () => {
          await dash.toggleRowPin(pinnedDoomed.name, true);
          await dash.toggleRowPin(survivor.name, true);
          expect(
            await dash.storedPins(workspace),
            'both pins are stored under the project key before the delete',
          ).toEqual(expect.arrayContaining([pinnedDoomed.id, survivor.id]));
        });

        await test.step(`Select ${BULK_DELETE_SELECTED_COUNT} of the ${BULK_DELETE_SEED_COUNT} and delete them`, async () => {
          await expect(
            dash.bulkDeleteControl,
            'the bulk-delete control is disabled while nothing is selected',
          ).toBeDisabled();
          await dash.selectRows(doomed.map((view) => view.name));
          await dash.bulkDeleteSelected();
        });

        await test.step('Exactly the selected rows are gone, and the overview is not', async () => {
          for (const view of doomed) {
            await expect(
              dash.row(view.name),
              `"${view.name}" was selected, so its row is gone`,
            ).toHaveCount(0);
          }
          await expect(
            dash.row(survivor.name),
            'the unselected view is still listed',
          ).toHaveCount(1);
          await expect(
            dash.row(DEFAULT_PROJECT_VIEW_NAME),
            'and the seeded Project overview, which this test never touched, survived',
          ).toHaveCount(1);
        });

        await test.step("And the project's own collection holds exactly those two", async () => {
          expect(
            (await ownedViewIds()).sort(),
            'server-side, the project keeps the survivor and its overview',
          ).toEqual([overviewId, survivor.id].sort());
          // By id, so "the overview survived" is a claim about the row that was
          // seeded rather than about something that merely carries its name.
          expect(
            await backendClient.getInsightsView(overviewId),
            'the overview is still readable by id',
          ).not.toBeNull();
          for (const view of doomed) {
            expect(
              await backendClient.getInsightsView(view.id),
              `"${view.name}" is deleted on the backend`,
            ).toBeNull();
          }
        });

        await test.step("The deleted view's pin is forgotten and the survivor's is kept", async () => {
          await expect
            .poll(() => dash.storedPins(workspace), {
              message: "the deleted view's pin is dropped from the stored list",
            })
            .not.toContain(pinnedDoomed.id);
          expect(
            await dash.storedPins(workspace),
            "and the survivor's pin is untouched",
          ).toContain(survivor.id);
          await expect(
            sidebar.link(survivor.name),
            "the survivor's sidebar link is still there",
          ).toBeVisible();
          await expect(
            sidebar.link(pinnedDoomed.name),
            "the deleted view's sidebar link is gone",
          ).toHaveCount(0);
        });
      },
    );
  },
);
