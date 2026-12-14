import { test as baseTest } from './environment-split-thread.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type ProjectRef } from '../core/backend';

export interface ProjectLeaderboardExperimentsRef {
  project: ProjectRef;
  otherProject: ProjectRef;
  /** An experiment logged to `project`, which its leaderboard must list. */
  ownExperimentName: string;
  /** An experiment logged to `otherProject`, which `project`'s leaderboard must not list. */
  otherExperimentName: string;
}

export interface ProjectLeaderboardExperimentsFixtures {
  projectLeaderboardExperiments: ProjectLeaderboardExperimentsRef;
}

/**
 * One experiment in the `project` fixture's project and one in a second project,
 * each on a dataset of its own, for asserting that an experiment widget on a
 * project dashboard lists only its own project's experiments.
 */
export const test = baseTest.extend<ProjectLeaderboardExperimentsFixtures>({
  projectLeaderboardExperiments: async (
    { sdkClient, backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const created = await sdkClient.python.createProject({ name: `${testNamespace}-proj-lb-other` });
    const otherProject: ProjectRef = { id: created.id, name: created.name };
    const seeds = [
      { project, dataset: `${testNamespace}-lb-ds`, experiment: `${testNamespace}-lb-own`, id: uuid7() },
      {
        project: otherProject,
        dataset: `${testNamespace}-lb-ds-other`,
        experiment: `${testNamespace}-lb-other`,
        id: uuid7(),
      },
    ];
    const datasetIds: string[] = [];

    try {
      for (const seed of seeds) {
        const dataset = await sdkClient.python.createDataset({
          project_name: seed.project.name,
          name: seed.dataset,
          description: 'project leaderboard scoping',
        });
        datasetIds.push(dataset.id);
        await backendClient.createExperiment({
          id: seed.id,
          name: seed.experiment,
          datasetName: seed.dataset,
          projectName: seed.project.name,
        });
      }

      await use({
        project,
        otherProject,
        ownExperimentName: seeds[0].experiment,
        otherExperimentName: seeds[1].experiment,
      });
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        const safe = async (what: string, fn: () => Promise<unknown>): Promise<void> => {
          try {
            await fn();
          } catch (err) {
            console.warn(`[projectLeaderboardExperiments fixture] delete warning for ${what}:`, err);
          }
        };
        for (const seed of seeds) {
          await safe(`experiment ${seed.experiment}`, () => backendClient.deleteExperiment(seed.id));
        }
        for (const id of datasetIds) {
          await safe(`dataset ${id}`, () => backendClient.deleteDataset(id));
        }
        await safe(`project ${otherProject.name}`, () =>
          backendClient.deleteProjectWithInsightsViews(otherProject.id),
        );
      }
    }
  },
});

export { expect } from './environment-split-thread.fixture';
