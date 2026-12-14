import { test as baseTest } from './otel-ttft-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { type InsightsViewRef } from '../core/backend';

export interface PinnedProjectOverviewFixtures {
  /**
   * A view in the project that no spec touches.
   *
   * The bystander for the seeding specs: "deleting the seeded default is final"
   * would pass just as well against a delete that took every view in the
   * project, so the project has to hold something the test never names and that
   * is asserted to survive.
   */
  bystanderProjectView: InsightsViewRef;
  /**
   * Registers an insights view for deletion at teardown.
   *
   * A register-callback rather than a seed fixture because the views these specs
   * care about are created by the SERVER, mid-test: the seeded "Project
   * overview"'s id first exists when `GET /insights-views/pinned` answers, so
   * there is nothing a seed fixture could know upfront.
   *
   * It is needed at all because nothing else would ever remove them. No project
   * delete cascades to an insights view, and `global-teardown`'s run-prefix
   * sweep only knows the workspace-scoped `/dashboards` collection — and the
   * name the server gives the seeded view carries no run prefix to match anyway.
   */
  registerInsightsViewCleanup: (id: string) => void;
}

/**
 * Teardown support for the server-seeded "Project overview" flow (opik#10253,
 * OPIK-9552): a bystander view the specs never touch, and a registry for the
 * views the server mints mid-test.
 */
export const test = baseTest.extend<PinnedProjectOverviewFixtures>({
  bystanderProjectView: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const name = `${testNamespace}-bystander-view`;
    let view: InsightsViewRef | null = null;
    try {
      view = await backendClient.createInsightsView({
        name,
        projectId: project.id,
        sections: [
          {
            id: `${testNamespace}-bystander-section-1`,
            title: `${testNamespace}-bystander-section`,
            widgets: [],
          },
        ],
      });
      await use(view);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        await deleteViewOrSweepByName(
          backendClient,
          project.id,
          view,
          name,
          'bystanderProjectView',
        );
      }
    }
  },

  registerInsightsViewCleanup: async ({ backendClient }, use, testInfo) => {
    const ids: string[] = [];
    await use((id: string) => {
      ids.push(id);
    });

    if (shouldLeaveArtifacts(testInfo)) {
      if (ids.length > 0) {
        console.warn(`[registerInsightsViewCleanup] leaving ${ids.join(', ')} for debugging`);
      }
      return;
    }

    for (const id of ids) {
      try {
        await backendClient.deleteInsightsView(id);
      } catch (err) {
        // Keep going: one undeletable view must not orphan the rest, and a
        // cleanup failure must not replace the test's own error.
        console.warn(`[registerInsightsViewCleanup] delete warning for ${id}:`, err);
      }
    }
  },
});

/**
 * Deletes a seeded view, or — when the create never handed back an id — finds it
 * by name in its project and deletes that.
 *
 * The second half is not defensive padding. `insights-views` stamps its own id
 * server-side, so a POST that commits and then loses its response leaves a view
 * that nothing else can find: no cascade reaches it from the project it names,
 * and the run-prefix sweep does not know the collection. The leak would be
 * permanent. (This is the same shape `projectScopedDashboard` uses.)
 */
async function deleteViewOrSweepByName(
  backendClient: {
    deleteInsightsView: (id: string) => Promise<void>;
    listInsightsViews: (args: { projectId?: string }) => Promise<InsightsViewRef[]>;
  },
  projectId: string,
  view: InsightsViewRef | null,
  name: string,
  label: string,
): Promise<void> {
  try {
    if (view !== null) {
      await backendClient.deleteInsightsView(view.id);
      return;
    }
    const orphans = (await backendClient.listInsightsViews({ projectId })).filter(
      (candidate) => candidate.name === name,
    );
    for (const orphan of orphans) {
      await backendClient.deleteInsightsView(orphan.id);
    }
  } catch (err) {
    console.warn(`[${label} fixture] view delete warning:`, err);
  }
}

export { expect } from './otel-ttft-spans.fixture';
