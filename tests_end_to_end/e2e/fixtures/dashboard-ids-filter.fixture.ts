import { expect } from '@playwright/test';
import { test as baseTest } from './reused-attachment-list.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { DashboardRef, InsightsViewRef, ProjectRef } from '../core/backend';

/** How many workspace dashboards `idsFilterDashboards` seeds. */
export const IDS_FILTER_DASHBOARD_COUNT = 5;
/** How many project-scoped insights views `idsFilterViews` seeds. */
export const IDS_FILTER_VIEW_COUNT = 3;

export interface IdsFilterDashboardsRef {
  /**
   * Every dashboard this fixture seeded, in seed order.
   *
   * More than the two the filter asks for, deliberately: the failure the `ids`
   * filter is most likely to have is being parsed and then dropped, and an
   * assertion over a collection that held only the requested rows would pass
   * against exactly that.
   */
  all: DashboardRef[];
  /** The two the spec names by id. */
  requested: DashboardRef[];
  /**
   * A dashboard no ids-filtered read in the spec may return, and whose `name`
   * and `description` are unique in the workspace.
   *
   * It is the operand for the AND assertions: an ids filter combined with a
   * name or description that only this one matches must answer nothing. ORed,
   * it would answer three.
   */
  excluded: DashboardRef;
}

export interface IdsFilterViewsRef {
  /** The project the views hang off — the `project` fixture's own. */
  project: ProjectRef;
  /** Every insights view this fixture seeded, in seed order. */
  all: InsightsViewRef[];
  /** The two the spec names by id. */
  requested: InsightsViewRef[];
}

export interface DashboardIdsFilterFixtures {
  idsFilterDashboards: IdsFilterDashboardsRef;
  idsFilterViews: IdsFilterViewsRef;
}

/**
 * Seeds for the `ids` query filter opik#10201 threaded into the shared query
 * path behind both dashboard collections.
 *
 * Two fixtures rather than one, because the two collections are independent
 * reads and most of the assertions need only one of them: a spec about
 * `dashboard_ids` has no use for a project, and one about `insights_view_ids`
 * has no use for five workspace dashboards. Only the cross-collection test
 * takes both.
 *
 * Seeded here rather than in the test for the reason every dashboard seed is:
 * nothing cascades to either collection — a dashboard does not hang off a
 * project, and `global-teardown`'s prefix sweep knows the workspace
 * `/dashboards` collection but not `insights-views` — so a test that seeded
 * inline and then failed an assertion would leave rows behind in the shared
 * workspace, where the next run's list reads would see them.
 */
export const test = baseTest.extend<DashboardIdsFilterFixtures>({
  idsFilterDashboards: async ({ backendClient, testNamespace }, use, testInfo) => {
    const created: DashboardRef[] = [];

    try {
      for (let i = 0; i < IDS_FILTER_DASHBOARD_COUNT; i++) {
        // Pushed one at a time rather than through a Promise.all: a create that
        // throws half way must still leave the earlier ids in `created`, or
        // teardown below cannot reach them.
        created.push(
          await backendClient.createDashboard({
            name: `${testNamespace}-dash-${i}`,
            // Unique per dashboard, so the last one's description can be a
            // filter operand that matches exactly one row in the workspace.
            description: `${testNamespace}-desc-${i}`,
          }),
        );
      }

      const ref: IdsFilterDashboardsRef = {
        all: created,
        requested: [created[0], created[1]],
        excluded: created[IDS_FILTER_DASHBOARD_COUNT - 1],
      };

      // The seed is only a seed if every row really exists and the ids are
      // distinct — two creates that collided, or one that answered with another
      // row's id, would make "exactly these two came back" meaningless.
      expect(new Set(created.map((d) => d.id)).size).toBe(IDS_FILTER_DASHBOARD_COUNT);
      const seeded = await backendClient.findDashboardFamilyByIds({
        collection: 'dashboards',
        name: testNamespace,
      });
      expect(seeded.status).toBe(200);
      expect(seeded.total).toBe(IDS_FILTER_DASHBOARD_COUNT);

      await testInfo.attach('opik.idsFilterDashboards', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        for (const dashboard of created) {
          // Each delete in its own try: one that fails must not orphan the
          // rest, and none may rethrow over the assertion that broke the test.
          try {
            await backendClient.deleteDashboard(dashboard.id);
          } catch (err) {
            console.warn(
              `[idsFilterDashboards fixture] delete warning for ${dashboard.name}:`,
              err,
            );
          }
        }
      }
    }
  },

  idsFilterViews: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const created: InsightsViewRef[] = [];

    try {
      for (let i = 0; i < IDS_FILTER_VIEW_COUNT; i++) {
        created.push(
          await backendClient.createInsightsView({
            name: `${testNamespace}-view-${i}`,
            projectId: project.id,
            sections: [
              { id: `${testNamespace}-view-${i}-section`, title: `${testNamespace}-section-${i}`, widgets: [] },
            ],
          }),
        );
      }

      const ref: IdsFilterViewsRef = {
        project,
        all: created,
        requested: [created[0], created[1]],
      };

      expect(new Set(created.map((v) => v.id)).size).toBe(IDS_FILTER_VIEW_COUNT);
      // Every view really landed in THIS project. Asserted as containment
      // rather than as a count, because a project-scoped read also returns
      // views whose own `project_id` is null — observed on staging, where a
      // workspace-level view left by an earlier run comes back under every
      // project. So the count is read by name below, and the project read is
      // only asked whether all three are attached: a view the backend filed
      // under no project would be missing from it.
      const scoped = await backendClient.findDashboardFamilyByIds({
        collection: 'insights-views',
        projectId: project.id,
      });
      expect(scoped.status).toBe(200);
      expect(scoped.ids).toEqual(expect.arrayContaining(created.map((v) => v.id)));

      const seeded = await backendClient.findDashboardFamilyByIds({
        collection: 'insights-views',
        name: testNamespace,
      });
      expect(seeded.status).toBe(200);
      expect(seeded.total).toBe(IDS_FILTER_VIEW_COUNT);

      await testInfo.attach('opik.idsFilterViews', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        for (const view of created) {
          try {
            await backendClient.deleteInsightsView(view.id);
          } catch (err) {
            console.warn(`[idsFilterViews fixture] delete warning for ${view.name}:`, err);
          }
        }
      }
      // `project` is the `project` fixture's own and tears itself down; an
      // insights view outlives the project it names, so the views above are
      // deleted here rather than left to that cascade, which does not exist.
    }
  },
});

export { expect } from './reused-attachment-list.fixture';
