import { expect } from '@playwright/test';
import { test as baseTest } from './dataset-repick-files.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { DashboardRef, InsightsViewRef, ProjectRef } from '../core/backend';

/**
 * How many dashboards each bulk-delete seed creates. Four so that three can be
 * deleted and one survives: with two, "exactly the selected rows went" is a
 * weaker claim than it looks, because a delete that took one row too many and
 * one too few would still leave a single survivor.
 */
export const BULK_DELETE_SEED_COUNT = 4;

/** How many of them the spec selects and deletes. */
export const BULK_DELETE_SELECTED_COUNT = 3;

export interface BulkDeleteDashboardsRef {
  /** Every workspace dashboard seeded, in seed order. */
  all: DashboardRef[];
  /** The three the spec ticks and deletes. */
  doomed: DashboardRef[];
  /**
   * The one the spec never selects, which must survive in the table, in
   * `GET /v1/private/dashboards`, and in the browser's stored pin list.
   *
   * The bystander a destructive test needs: "the three rows disappeared" would
   * be satisfied just as well by a bulk delete that took the whole collection.
   */
  survivor: DashboardRef;
}

export interface BulkDeleteProjectViewsRef {
  /** The project the views hang off — the `project` fixture's own. */
  project: ProjectRef;
  /** Every project-scoped view seeded, in seed order. */
  all: InsightsViewRef[];
  /** The three the spec ticks and deletes. */
  doomed: InsightsViewRef[];
  /** The one the spec never selects. */
  survivor: InsightsViewRef;
}

export interface DashboardBulkDeleteFixtures {
  bulkDeleteDashboards: BulkDeleteDashboardsRef;
  bulkDeleteProjectViews: BulkDeleteProjectViewsRef;
}

/**
 * Seeds for bulk delete on the two dashboard collections (opik#10257,
 * OPIK-9552).
 *
 * `DashboardsActionsPanel` is shared by the workspace list and a project's
 * list, and it posts to a different batch endpoint per scope
 * (`/v1/private/dashboards/delete-batch` against
 * `/v1/private/insights-views/delete-batch`). Its only unit test passes a
 * SINGLE id, so the multi-id case — the one a user reaches — is unexercised in
 * both scopes. Hence two fixtures: the scopes are independent writes, and a
 * spec about one has no use for the other's seed.
 *
 * Seeded here rather than in the test for the reason every dashboard seed is:
 * nothing cascades to either collection — a dashboard does not hang off a
 * project, and `global-teardown`'s prefix sweep knows the workspace
 * `/dashboards` collection but not `insights-views` — so a test that seeded
 * inline and then failed an assertion would leave rows behind in a shared
 * workspace, where the next run's list reads would see them.
 *
 * Teardown deletes every seeded row, including the three the test is expected
 * to have deleted already: `deleteDashboard` and `deleteInsightsView` both
 * swallow a 404, so a successful test tears down cleanly and a test that failed
 * BEFORE deleting them still leaves nothing behind.
 */
export const test = baseTest.extend<DashboardBulkDeleteFixtures>({
  bulkDeleteDashboards: async ({ backendClient, testNamespace }, use, testInfo) => {
    const created: DashboardRef[] = [];

    try {
      for (let i = 0; i < BULK_DELETE_SEED_COUNT; i++) {
        // Pushed one at a time rather than through a Promise.all: a create that
        // throws half way must still leave the earlier ids in `created`, or
        // teardown below cannot reach them.
        created.push(
          await backendClient.createDashboard({
            name: `${testNamespace}-bulk-${i}`,
            description: `${testNamespace}-bulk-desc-${i}`,
          }),
        );
      }

      // Distinct ids, or "exactly these three went" is meaningless: two creates
      // that collided, or one that answered with another row's id, would make
      // every assertion below compare a set against itself.
      expect(
        new Set(created.map((dashboard) => dashboard.id)).size,
        'every seeded dashboard has its own id',
      ).toBe(BULK_DELETE_SEED_COUNT);

      // And the collection really holds all four under this run's name, so the
      // post-delete count is being compared against a known starting point
      // rather than against whatever the shared workspace happened to contain.
      const seeded = await backendClient.findDashboardFamilyByIds({
        collection: 'dashboards',
        name: testNamespace,
      });
      expect(seeded.status).toBe(200);
      expect(seeded.total, 'the workspace collection holds the whole seed').toBe(
        BULK_DELETE_SEED_COUNT,
      );

      const ref: BulkDeleteDashboardsRef = {
        all: created,
        doomed: created.slice(0, BULK_DELETE_SELECTED_COUNT),
        survivor: created[BULK_DELETE_SEED_COUNT - 1],
      };
      await testInfo.attach('opik.bulkDeleteDashboards', {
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
              `[bulkDeleteDashboards fixture] delete warning for ${dashboard.name}:`,
              err,
            );
          }
        }
      }
    }
  },

  bulkDeleteProjectViews: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const created: InsightsViewRef[] = [];

    try {
      for (let i = 0; i < BULK_DELETE_SEED_COUNT; i++) {
        created.push(
          await backendClient.createInsightsView({
            name: `${testNamespace}-bulk-view-${i}`,
            projectId: project.id,
            sections: [
              {
                id: `${testNamespace}-bulk-view-${i}-section`,
                title: `${testNamespace}-bulk-section-${i}`,
                widgets: [],
              },
            ],
          }),
        );
      }

      expect(
        new Set(created.map((view) => view.id)).size,
        'every seeded view has its own id',
      ).toBe(BULK_DELETE_SEED_COUNT);

      // Containment rather than a count, deliberately. A project-scoped read
      // also returns views whose own `project_id` is null — observed on
      // staging, where a view left by an older run comes back under every
      // project — so the question asked here is only whether all four are
      // attached to THIS project. A view the backend filed under no project
      // would be missing from the list.
      const scoped = await backendClient.findDashboardFamilyByIds({
        collection: 'insights-views',
        projectId: project.id,
      });
      expect(scoped.status).toBe(200);
      expect(scoped.ids, 'every seeded view is in its own project').toEqual(
        expect.arrayContaining(created.map((view) => view.id)),
      );

      const ref: BulkDeleteProjectViewsRef = {
        project,
        all: created,
        doomed: created.slice(0, BULK_DELETE_SELECTED_COUNT),
        survivor: created[BULK_DELETE_SEED_COUNT - 1],
      };
      await testInfo.attach('opik.bulkDeleteProjectViews', {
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
            console.warn(`[bulkDeleteProjectViews fixture] delete warning for ${view.name}:`, err);
          }
        }
      }
      // `project` is the `project` fixture's own and tears itself down; an
      // insights view outlives the project it names, so the views above are
      // deleted here rather than left to a cascade that does not exist.
    }
  },
});

export { expect } from './dataset-repick-files.fixture';
