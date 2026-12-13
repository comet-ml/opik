import { test as baseTest, expect } from './emptied-source-versions.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type ProjectRef } from '../core/backend';

/**
 * Six traces, 100–600ms apart, in a project of their own.
 *
 * Six rather than one so the "At a glance" cards resolve to numbers a reader
 * would notice being wrong, and six *different* durations so the two latency
 * percentiles are genuinely two different aggregates — six identical ones would
 * also be what a p99 wired to the p50 query reported.
 */
const TRACE_DURATIONS_MS = [100, 200, 300, 400, 500, 600];

export interface ProjectOverviewTracesRef {
  /** The project the traces were written to — the `project` fixture's own. */
  project: ProjectRef;
  /**
   * How many traces the project holds, as the "Traces" card must report it.
   *
   * Carried rather than left to the spec to recount: it is the positive control
   * for every other card reading, so it has to be the number the fixture
   * actually wrote and verified, not a literal the spec repeats.
   */
  traceCount: number;
}

export interface ProjectOverviewFixtures {
  projectOverviewTraces: ProjectOverviewTracesRef;
}

/**
 * A project with enough traces for the seeded Project overview's stats cards to
 * show real numbers.
 *
 * Seeded through the REST client rather than the UI for the usual reason, and
 * with each trace's id minted at its own start time: the stats behind the cards
 * window on the id, so a trace whose id disagreed with its timestamps could land
 * outside the dashboard's date range and leave the cards reading zero.
 */
export const test = baseTest.extend<ProjectOverviewFixtures>({
  projectOverviewTraces: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const traceIds: string[] = [];
    try {
      for (const [i, durationMs] of TRACE_DURATIONS_MS.entries()) {
        const startTime = new Date(Date.now() - (i + 1) * 60_000);
        const id = uuid7(startTime);
        await backendClient.createTraceWithSource({
          id,
          projectName: project.name,
          name: `${testNamespace}-trace-${i}`,
          // The cards read `/traces/stats` with a `source = sdk` filter, as the
          // Logs page does; a trace written under any other source is invisible
          // to them and the whole seed would read as zero.
          source: 'sdk',
          input: `${testNamespace} in ${i}`,
          output: `${testNamespace} out ${i}`,
          startTime,
          endTime: new Date(startTime.getTime() + durationMs),
        });
        traceIds.push(id);
      }

      // The seed has to be queryable before the browser opens, or a card
      // reading "0" would be indistinguishable from the regression this spec is
      // looking for. Polled because trace ingestion is eventually consistent.
      await expect
        .poll(async () => (await backendClient.listTraceIds({ projectId: project.id })).length, {
          message: `the ${TRACE_DURATIONS_MS.length} seeded traces must be queryable before the dashboard is read`,
          timeout: 60_000,
        })
        .toBe(TRACE_DURATIONS_MS.length);

      const ref: ProjectOverviewTracesRef = {
        project,
        traceCount: TRACE_DURATIONS_MS.length,
      };
      await testInfo.attach('opik.projectOverviewTraces', {
        body: JSON.stringify(ref, null, 2),
        contentType: 'application/json',
      });
      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo) && traceIds.length > 0) {
        try {
          // Explicit: deleting the project does not take its traces, and the
          // run-prefix sweep in global-teardown does not know about them.
          await backendClient.deleteTraces(traceIds);
        } catch (err) {
          console.warn('[projectOverviewTraces fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './emptied-source-versions.fixture';
