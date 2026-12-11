import { expect } from '@playwright/test';
import { test as baseTest } from './ranked-leaderboard-experiments.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import type { DashboardRef } from '../core/backend';

export interface PinnableWorkspaceDashboardsRef {
  /** The one the spec pins from the table before opening it by link. */
  pinned: DashboardRef;
  /**
   * The one the spec leaves unpinned, and pins from its own page.
   *
   * Two rather than one because the claim is that the pill reflects the STORED
   * state: a single dashboard could only ever show one pill, and "the pill says
   * Unpin" would then also hold for a pill hard-wired to one label.
   */
  unpinned: DashboardRef;
}

export interface PinnableWorkspaceDashboardsFixtures {
  pinnableWorkspaceDashboards: PinnableWorkspaceDashboardsRef;
}

/**
 * Two workspace-scoped dashboards for the `/dashboards/$dashboardId` route
 * (opik#10257, OPIK-9552).
 *
 * Workspace-scoped, so `createDashboard` rather than `createInsightsView`: the
 * backend stamps `scope: workspace` on the former and the two collections are
 * read by different pages. A `projectId` passed to the workspace write would
 * not move the row.
 *
 * Seeded here rather than in the test because nothing cascades to a dashboard —
 * it does not hang off a project — so a test that created them inline and then
 * failed would leave them in a shared workspace until the run-prefix sweep at
 * the very end of the run, where the next list read would already have seen
 * them.
 */
export const test = baseTest.extend<PinnableWorkspaceDashboardsFixtures>({
  pinnableWorkspaceDashboards: async ({ backendClient, testNamespace }, use, testInfo) => {
    const created: DashboardRef[] = [];

    try {
      for (const role of ['pinned', 'unpinned'] as const) {
        created.push(
          await backendClient.createDashboard({
            name: `${testNamespace}-link-${role}`,
            description: `${testNamespace}-link-${role}-desc`,
          }),
        );
      }
      expect(
        new Set(created.map((dashboard) => dashboard.id)).size,
        'the two dashboards have distinct ids, or the two pill assertions are the same assertion',
      ).toBe(2);

      const ref: PinnableWorkspaceDashboardsRef = {
        pinned: created[0],
        unpinned: created[1],
      };
      await testInfo.attach('opik.pinnableWorkspaceDashboards', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        for (const dashboard of created) {
          try {
            await backendClient.deleteDashboard(dashboard.id);
          } catch (err) {
            console.warn(
              `[pinnableWorkspaceDashboards fixture] delete warning for ${dashboard.name}:`,
              err,
            );
          }
        }
      }
    }
  },
});

export { expect } from './ranked-leaderboard-experiments.fixture';
