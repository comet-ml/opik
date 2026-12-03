import { test as baseTest } from './syncable-test-suite.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type BackendClient, type TraceBatchSeed } from '../core/backend';

/** One seeded conversation: a `thread_id` and the traces that materialise it. */
export interface DeletableThreadRef {
  threadId: string;
  /** The thread's own traces, oldest first. Exactly {@link TURNS_PER_THREAD}. */
  traceIds: string[];
}

export interface DeletableThreadsRef {
  projectId: string;
  projectName: string;
  /** The two threads the spec ticks and deletes from the threads actions panel. */
  bulk: [DeletableThreadRef, DeletableThreadRef];
  /** The thread the spec deletes from the thread details panel's Actions menu. */
  panel: DeletableThreadRef;
  /**
   * The bystander: a thread the spec never selects, never opens and never
   * deletes.
   *
   * Load-bearing rather than decorative. Both deletes under test are batch
   * calls scoped by project (`POST /v1/private/traces/threads/delete` takes a
   * `project_id` and an id list), so "the target thread is gone" is satisfied
   * just as well by a delete that took every thread in the project — and the
   * cascade makes that a trace delete too. Naming a thread nobody touches, and
   * asserting it keeps BOTH of its traces, is what separates the two.
   */
  bystander: DeletableThreadRef;
  /** All four, in seed order: bulk[0], bulk[1], panel, bystander. */
  all: DeletableThreadRef[];
  /** Every seeded trace id, across all four threads. */
  allTraceIds: string[];
}

export interface DeletableThreadsFixtures {
  deletableThreads: DeletableThreadsRef;
}

/**
 * Traces per thread. Two, not one, because the subject includes the CASCADE:
 * a delete that removed the thread row and one of its traces, or that removed
 * the traces of the wrong thread, both read as correct against a one-trace
 * seed. Two per thread over four threads gives an 8-trace population where
 * every intermediate answer (8 -> 4 -> 2) is a distinct number.
 */
const TURNS_PER_THREAD = 2;
const THREAD_COUNT = 4;

/**
 * How far back the oldest trace sits, and the gap between consecutive ones.
 *
 * Seeded within the last couple of minutes on purpose. A deployment running
 * `UuidV7TimestampValidator` in reject mode refuses a caller-minted id outside
 * its window (staging: PT24H), and the Threads tab has no `alltime` preset so
 * its read is always windowed — rows at "about now" are the one instant that
 * satisfies both without the spec having to state a range wider than the
 * environment allows.
 */
const OLDEST_OFFSET_MS = 120_000;
const TRACE_GAP_MS = 1_000;
/** Each trace is one second long, so no thread reports a null duration. */
const TRACE_DURATION_MS = 1_000;

/** How long the eight traces may take to aggregate into four thread rows. */
const AGGREGATED_TIMEOUT_MS = 120_000;
const AGGREGATED_POLL_MS = 2_000;

/**
 * Block until all four threads have been aggregated into `trace_threads` and
 * each one holds exactly its own two traces.
 *
 * Exactly, not at-least, and per thread rather than in total: this fixture
 * exists for a spec whose every assertion is an absence, and an absence over a
 * seed that never landed cannot fail. If the eighth trace were still in flight
 * when the browser opened, "thread 3 has no traces left" would pass having
 * verified nothing.
 */
async function waitForAggregated(
  backendClient: BackendClient,
  projectId: string,
  threads: DeletableThreadRef[],
): Promise<void> {
  const start = Date.now();
  let lastSeen = 'nothing yet';
  while (Date.now() - start < AGGREGATED_TIMEOUT_MS) {
    const { total, threads: rows } = await backendClient.listThreads({
      projectId,
      size: threads.length * 4,
    });
    const found = new Set(rows.map((row) => row.id));
    if (total === threads.length && threads.every((thread) => found.has(thread.threadId))) {
      // The thread rows exist; now check each one owns the right traces. The
      // listing's own `number_of_messages` is an aggregate the delete also has
      // to move, so it is not the thing to gate on — the trace ids are.
      const perThread = await Promise.all(
        threads.map(async (thread) => ({
          thread,
          traceIds: (
            await backendClient.listThreadTraces({ projectId, threadId: thread.threadId })
          ).map((trace) => trace.id),
        })),
      );
      const wrong = perThread.filter(
        ({ thread, traceIds }) =>
          traceIds.length !== thread.traceIds.length ||
          [...traceIds].sort().join() !== [...thread.traceIds].sort().join(),
      );
      if (wrong.length === 0) return;
      lastSeen = wrong
        .map(({ thread, traceIds }) => `${thread.threadId}: ${traceIds.length} trace(s)`)
        .join(', ');
    } else {
      lastSeen = `${total} thread row(s), ids [${[...found].sort().join(', ')}]`;
    }
    await new Promise((resolve) => setTimeout(resolve, AGGREGATED_POLL_MS));
  }
  throw new Error(
    `[deletableThreads fixture] project ${projectId} did not settle on ${threads.length} ` +
      `threads of ${TURNS_PER_THREAD} traces each within ${Date.now() - start}ms — saw ${lastSeen}`,
  );
}

/**
 * Four conversations of two traces each, in one project, for a spec that
 * deletes three of them through the UI and watches the fourth survive.
 *
 * Why a fixture rather than seeding in the test: the spec's own subject is a
 * destructive action, so its last step legitimately leaves most of the seed
 * gone — but only if every step before it passed. A trailing cleanup step is
 * skipped the moment anything throws, which is exactly when the project is
 * left dirtiest. Teardown here deletes by id and tolerates the ids the test
 * already removed.
 *
 * Seeded in ONE `POST /v1/private/traces/batch`. Eight separate writes is
 * eight round trips to a cloud backend and the quickest route to the workspace
 * ingestion rate limit, which surfaces as a half-landed seed.
 */
export const test = baseTest.extend<DeletableThreadsFixtures>({
  deletableThreads: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const oldest = Date.now() - OLDEST_OFFSET_MS;

    const labels = ['bulk-a', 'bulk-b', 'panel', 'bystander'] as const;
    const traces: TraceBatchSeed[] = [];
    const threads: DeletableThreadRef[] = labels.map((label, threadIndex) => {
      const threadId = `${testNamespace}-dt-${label}`;
      const traceIds: string[] = [];
      for (let turn = 0; turn < TURNS_PER_THREAD; turn++) {
        const startTime = new Date(
          oldest + (threadIndex * TURNS_PER_THREAD + turn) * TRACE_GAP_MS,
        );
        const id = uuid7(startTime);
        traceIds.push(id);
        traces.push({
          id,
          name: `${threadId}-turn-${turn}`,
          threadId,
          // Distinct per turn and per thread, so a panel rendering the wrong
          // conversation is readable rather than plausible.
          input: { question: `${label} question ${turn}` },
          output: { answer: `${label} answer ${turn}` },
          startTime,
          endTime: new Date(startTime.getTime() + TRACE_DURATION_MS),
        });
      }
      return { threadId, traceIds };
    });

    if (threads.length !== THREAD_COUNT) {
      throw new Error(
        `[deletableThreads fixture] expected ${THREAD_COUNT} threads, built ${threads.length}`,
      );
    }

    let seeded = false;
    try {
      await backendClient.createTracesBatch({ projectName: project.name, traces });
      seeded = true;

      await waitForAggregated(backendClient, project.id, threads);

      const ref: DeletableThreadsRef = {
        projectId: project.id,
        projectName: project.name,
        bulk: [threads[0], threads[1]],
        panel: threads[2],
        bystander: threads[3],
        all: threads,
        allTraceIds: traces.map((trace) => trace.id),
      };

      await testInfo.attach('opik.deletableThreads', {
        body: JSON.stringify(
          {
            projectId: ref.projectId,
            threads: threads.map((thread) => ({
              threadId: thread.threadId,
              traceIds: thread.traceIds,
            })),
          },
          null,
          2,
        ),
        contentType: 'application/json',
      });

      await use(ref);
    } finally {
      // Explicit and by id: deleting a project does not take its traces with
      // it, and `global-teardown`'s run-prefix sweep does not know about traces
      // at all. The test deletes most of these itself, through the control
      // under test — the endpoint answers the same for an id that is already
      // gone, so this stays a single call either way.
      if (seeded && !shouldLeaveArtifacts(testInfo)) {
        try {
          await backendClient.deleteTraces(traces.map((trace) => trace.id));
        } catch (err) {
          console.warn('[deletableThreads fixture] trace delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './syncable-test-suite.fixture';
