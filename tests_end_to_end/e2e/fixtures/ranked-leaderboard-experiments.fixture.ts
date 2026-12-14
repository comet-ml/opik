import { expect } from '@playwright/test';
import { test as baseTest } from './dashboard-bulk-delete.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type ProjectRef } from '../core/backend';

/**
 * The three experiments, in the order they are CREATED.
 *
 * The order is load-bearing and it is neither the ranked order nor its reverse:
 * mid, low, high ranks as high, mid, low. A leaderboard that ignored its
 * ranking metric and listed the experiments by creation time — the plausible
 * way for a ranking to be wrong — would render mid, low, high (or high, low,
 * mid reversed), and neither matches.
 *
 * Each average is also NOT one of its own experiment's item scores: 0.5 is the
 * mean of 0.4 and 0.6, 0.1 of 0.0 and 0.2, 0.9 of 0.8 and 1.0. So a cell that
 * reported one item's score rather than the experiment's average cannot match
 * either, and nor can one that reported a sum (1.0, 0.2, 1.8).
 */
const RANKED_SEEDS = [
  { label: 'mid', itemScores: [0.4, 0.6], average: 0.5, expectedRank: 2 },
  { label: 'low', itemScores: [0.0, 0.2], average: 0.1, expectedRank: 3 },
  { label: 'high', itemScores: [0.8, 1.0], average: 0.9, expectedRank: 1 },
] as const;

export interface RankedExperimentRef {
  id: string;
  name: string;
  /** The average the server must roll this experiment's item scores up to. */
  average: number;
  /** Its 1-based position once ranked highest-first. */
  expectedRank: number;
}

export interface RankedLeaderboardExperimentsRef {
  /** The project the experiments were logged to — the `project` fixture's own. */
  project: ProjectRef;
  /** The feedback score every item carries, and the one the widget ranks on. */
  scoreName: string;
  datasetId: string;
  datasetName: string;
  /** The experiments in CREATION order: mid, low, high. */
  created: RankedExperimentRef[];
  /** The same experiments in the order a highest-first ranking must render them. */
  ranked: RankedExperimentRef[];
}

export interface RankedLeaderboardExperimentsFixtures {
  rankedLeaderboardExperiments: RankedLeaderboardExperimentsRef;
}

/**
 * Three experiments over one dataset whose score averages are 0.5, 0.1 and 0.9,
 * for asserting what an Experiments Leaderboard widget RANKS and SHOWS.
 *
 * Distinct from `projectLeaderboardExperiments`, which seeds one experiment per
 * project to assert the widget's project SCOPING and carries no scores at all.
 * Nothing about that shape can observe an ordering, so this is a second seed
 * rather than an extension of it.
 *
 * Two scored traces per experiment, linked through experiment items, because an
 * average over a single item is also what a widget reading the item's own score
 * would report.
 *
 * The fixture does not hand over until the server's own roll-up equals the three
 * averages. That poll is the discriminator: `useExperimentsFeedbackScores` only
 * offers a ranking metric once the project's experiments report that score, so
 * a widget added before the roll-up landed would rank on nothing and still
 * render three rows — a test that could not fail.
 */
export const test = baseTest.extend<RankedLeaderboardExperimentsFixtures>({
  rankedLeaderboardExperiments: async (
    { sdkClient, backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const scoreName = `${testNamespace}-accuracy`;
    const datasetName = `${testNamespace}-rank-ds`;
    const experimentIds: string[] = [];
    let datasetId: string | null = null;
    const traceIds: string[] = [];

    try {
      const dataset = await sdkClient.python.createDataset({
        project_name: project.name,
        name: datasetName,
        description: 'experiments leaderboard ranking',
        items: [
          { input: 'ranked question one', expected_output: 'ranked answer one' },
          { input: 'ranked question two', expected_output: 'ranked answer two' },
        ] as unknown as Array<Record<string, unknown>>,
      });
      datasetId = dataset.id;
      const datasetItemIds = (await backendClient.getDatasetItems(dataset.id)).map(
        (item) => item.id,
      );
      expect(
        datasetItemIds.length,
        'the dataset holds one item per scored trace, or an experiment cannot link both',
      ).toBe(RANKED_SEEDS[0].itemScores.length);

      const created: RankedExperimentRef[] = [];
      for (const seed of RANKED_SEEDS) {
        const name = `${testNamespace}-${seed.label}`;
        const experimentId = uuid7();
        const seedTraceIds: string[] = [];

        for (const [i, value] of seed.itemScores.entries()) {
          const startTime = new Date(Date.now() - 60_000);
          const id = uuid7(startTime);
          await backendClient.createTraceWithSource({
            id,
            projectName: project.name,
            name: `${name}-trace-${i}`,
            source: 'sdk',
            startTime,
            endTime: new Date(startTime.getTime() + 1_000),
          });
          traceIds.push(id);
          seedTraceIds.push(id);
          // The BATCH score write, not the by-id one: that one 404s until the
          // trace it names is readable, so scoring a trace written moments ago
          // is a race whose failure lands on the seed rather than on anything
          // the spec asserts.
          await backendClient.setTraceFeedbackScores({
            projectName: project.name,
            scores: [{ traceId: id, name: scoreName, value }],
          });
        }

        await backendClient.createExperiment({
          id: experimentId,
          name,
          datasetName,
          projectName: project.name,
        });
        experimentIds.push(experimentId);
        await backendClient.createExperimentItems(
          seedTraceIds.map((traceId, i) => ({
            experimentId,
            datasetItemId: datasetItemIds[i],
            traceId,
          })),
        );

        created.push({
          id: experimentId,
          name,
          average: seed.average,
          expectedRank: seed.expectedRank,
        });
      }

      // The whole answer, not just the averages one at a time: the dataset is
      // this run's own, so the read is a closed set, and comparing the whole
      // map catches a roll-up that landed on the wrong experiment as well as
      // one that landed on the wrong number.
      await expect
        .poll(
          async () => {
            const rollups = await backendClient.listExperimentScoreAverages({
              datasetId: dataset.id,
            });
            return Object.fromEntries(
              rollups.map((rollup) => [rollup.name, rollup.feedbackScores[scoreName]]),
            );
          },
          {
            message:
              'the server must roll the item scores up to 0.5 / 0.1 / 0.9 before the widget ' +
              'is added — a leaderboard ranked on a score the API does not report yet is a ' +
              'test that cannot fail',
            timeout: 120_000,
          },
        )
        .toEqual(Object.fromEntries(created.map((exp) => [exp.name, exp.average])));

      const ref: RankedLeaderboardExperimentsRef = {
        project,
        scoreName,
        datasetId: dataset.id,
        datasetName,
        created,
        ranked: [...created].sort((a, b) => a.expectedRank - b.expectedRank),
      };
      await testInfo.attach('opik.rankedLeaderboardExperiments', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        const safe = async (what: string, fn: () => Promise<unknown>): Promise<void> => {
          try {
            await fn();
          } catch (err) {
            console.warn(`[rankedLeaderboardExperiments fixture] delete warning for ${what}:`, err);
          }
        };
        // Experiments before the dataset they reference; the traces explicitly,
        // because no project delete cascades to them.
        for (const experimentId of experimentIds) {
          await safe(`experiment ${experimentId}`, () =>
            backendClient.deleteExperiment(experimentId),
          );
        }
        if (datasetId !== null) {
          await safe(`dataset ${datasetName}`, () => backendClient.deleteDataset(datasetId!));
        }
        if (traceIds.length > 0) {
          await safe(`${traceIds.length} traces`, () => backendClient.deleteTraces(traceIds));
        }
      }
    }
  },
});

export { expect } from './dashboard-bulk-delete.fixture';
