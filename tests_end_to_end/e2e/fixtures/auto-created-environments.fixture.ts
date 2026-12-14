import { expect } from '@playwright/test';
import { test as baseTest } from './environment-split-thread.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';
import { uuid7, type TraceBatchSeed } from '../core/backend';

/** One trace batch, and the brand-new environment name every trace in it carries. */
export interface AutoCreateEnvironmentBatch {
  environment: string;
  traces: TraceBatchSeed[];
}

export interface AutoCreatedEnvironmentsRef {
  projectId: string;
  projectName: string;
  /**
   * The prefix every name in this seed shares, and nothing else in the
   * workspace does — asserted below.
   *
   * It is what the Environments tab's "Search by name" box takes, which is the
   * only way a spec can assert an EXACT row set on a page that lists a shared
   * workspace's registry.
   */
  namePrefix: string;
  /** One brand-new environment name per batch, in send order. */
  names: string[];
  /** The batches, one per name, built but NOT written — the spec sends them. */
  batches: AutoCreateEnvironmentBatch[];
  /** Every trace id in the seed, sorted — the answer an unfiltered project read must give. */
  allTraceIds: string[];
  /** The trace ids carrying `environment`, sorted — the answer a filter on it must give. */
  traceIdsIn(environment: string): string[];
}

export interface AutoCreatedEnvironmentsFixtures {
  autoCreatedEnvironments: AutoCreatedEnvironmentsRef;
}

/**
 * How many batches go out at once, and why the number is this one.
 *
 * `environment.autoCreateConcurrency` defaults to 10 (`config.yml`): batches
 * beyond that many in flight on one pod skip auto-create and leave the name to
 * the next batch carrying it. 16 is comfortably over the default on any pod
 * count, so the skip path — the one opik#10054's fix has to survive without
 * hanging the write — is reached on stock configuration, with no environment
 * variable to set.
 *
 * Deliberately NOT a number the spec asserts anything about: how many of the 16
 * survive the first burst depends on pod count and timing, and pinning it would
 * be flake.
 */
export const CONCURRENT_BATCHES = 16;

/**
 * Traces per batch. More than one so "the batch landed" is a claim about the
 * whole batch rather than about a single row, and small enough that 16 batches
 * stay a light seed.
 */
export const TRACES_PER_BATCH = 2;

/**
 * `environment.maxPerWorkspace` (`config.yml`, `OPIK_ENVIRONMENT_MAX_PER_WORKSPACE`).
 *
 * Mirrored here only to fail the fixture with a legible message: over the cap,
 * `findNamesToCreate` silently returns fewer names than it was asked for, and
 * from inside the spec that is indistinguishable from the auto-create path
 * being broken.
 */
const ENVIRONMENT_CAP = 100;

/**
 * The names `Environment.NAME_PATTERN` accepts, with its 150-character cap.
 * A name outside it is dropped by `bulkCreate`'s own filter, silently.
 */
const ACCEPTED_NAME = /^[A-Za-z0-9_-]{1,150}$/;

/**
 * 16 trace batches, each naming an environment the workspace has never seen,
 * for the concurrency half of opik#10054 (OPIK-9508).
 *
 * ## What this fixture does and does not do
 *
 * It PLANS the seed and proves its premises; it writes nothing. The writes are
 * the behaviour under test — whether a burst of concurrent batches naming new
 * environments is all accepted, and how the registry catches up — so they
 * belong in the spec, where their statuses and timings can be asserted.
 *
 * What the fixture owns is the lifecycle, which it can because every id is
 * minted up front: at teardown it deletes the traces and then the environments
 * the spec's writes caused to exist. Environments cascade with neither the
 * project nor the run-prefix sweep in `global-teardown.ts`, the workspace is
 * shared, and the registry has a hard cap — so a spec that leaked 16 of them
 * per run would eventually stop every other environment test in the estate.
 * They are deleted BY ID resolved from this fixture's own names, never by a
 * looser sweep.
 *
 * ## The premises, all asserted before `use()`
 *
 *  - **None of the 16 names is in the registry**, and **no name already there
 *    shares `namePrefix`**. The second is what lets the UI half assert an exact
 *    row set: the Environments tab lists the whole workspace, so "my 16 are
 *    among them" would pass over a page that also leaked somebody else's.
 *  - **Every name is one the backend will accept.** `testNamespace` is built
 *    from the run prefix and the test title, neither of which this fixture
 *    controls, and `bulkCreate` drops a name failing `NAME_PATTERN` without
 *    error — which from inside the spec reads as auto-create being broken.
 *  - **The workspace has room for 16 more.** Over the cap the backend creates a
 *    prefix of what it was asked for and logs it, so the spec would see a short
 *    registry and report the product.
 */
export const test = baseTest.extend<AutoCreatedEnvironmentsFixtures>({
  autoCreatedEnvironments: async ({ backendClient, project, testNamespace }, use, testInfo) => {
    const namePrefix = `${testNamespace}-env-`;
    const names = Array.from(
      { length: CONCURRENT_BATCHES },
      (_, i) => `${namePrefix}${String(i + 1).padStart(2, '0')}`,
    );

    const base = new Date();
    const batches: AutoCreateEnvironmentBatch[] = names.map((environment, batchIndex) => ({
      environment,
      traces: Array.from({ length: TRACES_PER_BATCH }, (_, traceIndex) => {
        // Ordered a few ms apart so the Logs table has a stable order to
        // render; the spec asserts id SETS, so the spacing is presentational.
        const start = new Date(base.getTime() + (batchIndex * TRACES_PER_BATCH + traceIndex) * 10);
        return {
          id: uuid7(),
          name: `${testNamespace}-trace-${batchIndex + 1}-${traceIndex + 1}`,
          input: { prompt: `which environment is batch ${batchIndex + 1} in` },
          output: { answer: environment },
          startTime: start,
          endTime: new Date(start.getTime() + 900),
          environment,
        } satisfies TraceBatchSeed;
      }),
    }));

    const sorted = (values: string[]) => [...values].sort();
    const allTraceIds = sorted(batches.flatMap((b) => b.traces.map((t) => t.id)));
    const traceIdsIn = (environment: string) => {
      const batch = batches.find((b) => b.environment === environment);
      if (batch === undefined) {
        throw new Error(`traceIdsIn('${environment}'): not a name this fixture planned`);
      }
      return sorted(batch.traces.map((t) => t.id));
    };

    // ---- premises ----

    expect(new Set(names).size, 'the 16 planned environment names are distinct').toBe(names.length);
    for (const name of names) {
      expect(name, `'${name}' is a name the backend will accept`).toMatch(ACCEPTED_NAME);
    }
    expect(new Set(allTraceIds).size, 'the seed minted no duplicate trace id').toBe(
      CONCURRENT_BATCHES * TRACES_PER_BATCH,
    );

    const before = await backendClient.listEnvironments();
    const beforeNames = before.map((e) => e.name);
    for (const name of names) {
      expect(
        beforeNames,
        `'${name}' must be a name the workspace does not know yet — otherwise the spec ` +
          'would assert that auto-create registered something that was already there',
      ).not.toContain(name);
    }
    expect(
      beforeNames.filter((name) => name.toLowerCase().includes(namePrefix.toLowerCase())),
      `no environment already in the workspace may share the '${namePrefix}' prefix: the ` +
        'Environments tab search is how the UI half asserts an exact row set',
    ).toEqual([]);
    expect(
      before.length + CONCURRENT_BATCHES,
      `the workspace must have room for ${CONCURRENT_BATCHES} more environments under the ` +
        `${ENVIRONMENT_CAP} cap (environment.maxPerWorkspace); it holds ${before.length}`,
    ).toBeLessThanOrEqual(ENVIRONMENT_CAP);

    const ref: AutoCreatedEnvironmentsRef = {
      projectId: project.id,
      projectName: project.name,
      namePrefix,
      names,
      batches,
      allTraceIds,
      traceIdsIn,
    };

    await testInfo.attach('opik.autoCreatedEnvironments', {
      body: JSON.stringify({ ...ref, traceIdsIn: undefined }, null, 2),
      contentType: 'application/json',
    });

    try {
      await use(ref);
    } finally {
      if (!shouldLeaveArtifacts(testInfo)) {
        // Swallow-and-warn, never rethrow: a delete that failed here would
        // replace whichever assertion actually broke the test. The ids are
        // planned rather than confirmed written, so a run that failed before
        // the burst asks the backend to delete rows that never existed — which
        // is exactly why this is wrapped.
        try {
          await backendClient.deleteTraces(ref.allTraceIds);
        } catch (err) {
          console.warn('[autoCreatedEnvironments fixture] trace delete warning:', err);
        }
        try {
          const wanted = new Set(names);
          const mine = (await backendClient.listEnvironments()).filter((e) => wanted.has(e.name));
          await backendClient.deleteEnvironments(mine.map((e) => e.id));
        } catch (err) {
          console.warn('[autoCreatedEnvironments fixture] environment delete warning:', err);
        }
      }
    }
  },
});

export { expect } from './environment-split-thread.fixture';
