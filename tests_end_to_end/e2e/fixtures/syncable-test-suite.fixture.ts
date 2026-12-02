import { expect } from '@playwright/test';
import { test as baseTest } from './otel-span-type-spans.fixture';
import { shouldLeaveArtifacts } from '../core/artifacts';

/**
 * One seeded test case, as the suite holds it before any sync.
 *
 * `data` is the MATCH KEY: `item_sync.plan_sync` buckets existing items by a
 * sorted JSON dump of `data` alone, so two cases with the same data and
 * different assertions are the same item to a sync. Every item here therefore
 * has distinct data, so which item a sync matched is never ambiguous.
 */
export interface SyncableSuiteItem {
  /** Stable handle a test names the item by — `A`, `B`, `C`. */
  key: string;
  data: Record<string, unknown>;
  assertions: string[];
  description: string;
}

export interface SyncableTestSuiteRef {
  id: string;
  name: string;
  projectId: string;
  projectName: string;
  /** The three cases the suite was seeded with, in the order they were sent. */
  seededItems: SyncableSuiteItem[];
  /** Each seeded item's backend id, by key — what a sync must preserve or delete. */
  idsByKey: Record<string, string>;
  /** The suite-level assertions, which no sync in the spec supplies again. */
  globalAssertions: string[];
  /** The suite-level execution policy, likewise never supplied again. */
  runsPerItem: number;
  passThreshold: number;
  /** The version the suite is on before any sync — `v2`, after create + insert. */
  versionNameBeforeSync: string | null;
}

export interface SyncableTestSuiteFixtures {
  syncableTestSuite: SyncableTestSuiteRef;
}

/**
 * The suite-level settings, deliberately both non-default.
 *
 * `runs_per_item: 1, pass_threshold: 1` is `DEFAULT_EXECUTION_POLICY`, and
 * `sync` compares what it is given against the suite's current policy before
 * deciding whether to write one (`_changed_settings`). A seed on the default
 * could not tell "the sync left the policy alone" from "the sync wrote the
 * default over it", because the two end in the same row.
 */
const GLOBAL_ASSERTIONS = [
  'The answer is written in full sentences.',
  'The answer names the policy it relies on.',
];
const RUNS_PER_ITEM = 3;
const PASS_THRESHOLD = 2;

/**
 * Three cases: one a sync will DELETE, one it will EDIT, one it must leave
 * entirely alone.
 *
 * The untouched case is what makes the other two mean something. A sync that
 * rewrote every item it matched — losing each one's id, and with it its
 * experiment history — would satisfy "B kept its id" only by accident, and a
 * sync that deleted more than it was asked to would still report the right
 * final count if the list it was given happened to re-add the casualties.
 */
const SEEDED_ITEMS: readonly SyncableSuiteItem[] = [
  {
    key: 'A',
    data: { question: 'how do I request a refund?' },
    assertions: ['The answer explains the refund window.'],
    description: 'A — the case the sync omits, so the sync must delete it',
  },
  {
    key: 'B',
    data: { question: 'how do I change my address?' },
    assertions: ['The answer links to the address form.'],
    description: 'B — the case the sync edits, so the sync must keep its id',
  },
  {
    key: 'C',
    data: { question: 'how do I close my account?' },
    assertions: ['The answer names the retention period.'],
    description: 'C — the case the sync repeats unchanged, so nothing must happen to it',
  },
];

/**
 * A real test suite holding three cases, suite-level assertions and a
 * non-default execution policy — the state a `TestSuite.sync` acts ON.
 *
 * The sync itself is NOT here. It is the subject, so it belongs in the test
 * where its failure is legible; the fixture's job is the state before it and
 * the delete after it. What the fixture does own is proving the seed: the three
 * ids are read back off the backend and asserted distinct, because every
 * assertion in the spec is of the form "this id survived" or "this id is gone",
 * and two items that had collided onto one id would make several of those
 * trivially true.
 *
 * Seeded through the bridge in one call. `create_test_suite` takes the
 * suite-level assertions, the policy and the items together, so the suite
 * reaches `v2` (the creation version, then the insert's) before the spec runs —
 * which is what lets the spec name `v3` as the version a sync cuts.
 *
 * Teardown deletes the suite. Suites share storage with datasets and do not
 * cascade with the project; `global-teardown.ts`'s prefix sweep does know about
 * datasets, but the delete is explicit so the suite is gone by the end of the
 * test rather than the end of the run.
 */
export const test = baseTest.extend<SyncableTestSuiteFixtures>({
  syncableTestSuite: async (
    { sdkClient, backendClient, project, testNamespace },
    use,
    testInfo,
  ) => {
    const name = `${testNamespace}-sync-suite`;

    const created = await sdkClient.python.createTestSuite({
      name,
      project_name: project.name,
      description: `seeded by ${testInfo.title}`,
      global_assertions: [...GLOBAL_ASSERTIONS],
      runs_per_item: RUNS_PER_ITEM,
      pass_threshold: PASS_THRESHOLD,
      items: SEEDED_ITEMS.map((item) => ({
        data: { ...item.data },
        assertions: [...item.assertions],
        description: item.description,
      })),
    });

    // ---- the seed is proven, and SETTLED, before the spec touches it ----

    // Two consecutive agreeing reads, not one. `TestSuite.sync` plans
    // client-side from its own `get_items()` call, so what that read sees
    // decides the plan — and a single post-insert read is not enough to say the
    // items endpoint has settled: a 2.4.4 staging run saw a sync report two
    // deletions where one was due, which is the arithmetic of an existing item
    // appearing twice in the read it planned from (the duplicate falls out
    // unmatched and is deleted beside the item the list genuinely omitted).
    // Waiting for a stable answer here keeps that out of the assertions, where
    // it would read as the product deleting too much.
    const settledIds = await (async () => {
      let previous: string | null = null;
      const deadline = Date.now() + 60_000;
      for (;;) {
        const read = await backendClient.listDatasetItemsAtVersion({ datasetId: created.id });
        const signature = JSON.stringify(read.items.map((item) => item.id).sort());
        if (previous !== null && signature === previous) return signature;
        previous = signature;
        if (Date.now() > deadline) return signature;
        await new Promise((r) => setTimeout(r, 500));
      }
    })();

    const live = await backendClient.listDatasetItemsAtVersion({ datasetId: created.id });
    expect(
      JSON.stringify(live.items.map((item) => item.id).sort()),
      'the items read has settled — two consecutive reads agreed, and this third one still does',
    ).toBe(settledIds);
    expect(
      live.total,
      'the suite holds exactly the three seeded cases before any sync — every claim below is ' +
        'about which of these three ids survived it',
    ).toBe(SEEDED_ITEMS.length);

    const idsByKey: Record<string, string> = {};
    for (const seeded of SEEDED_ITEMS) {
      const matches = live.items.filter(
        (item) => JSON.stringify(item.data) === JSON.stringify(seeded.data),
      );
      expect(
        matches,
        `exactly one seeded case carries ${seeded.key}'s data — plan_sync matches on data ` +
          'alone, so a duplicate would make which item a sync edited ambiguous',
      ).toHaveLength(1);
      idsByKey[seeded.key] = matches[0].id;
    }
    expect(
      new Set(Object.values(idsByKey)).size,
      'the three seeded cases have three distinct ids',
    ).toBe(SEEDED_ITEMS.length);

    const versionNameBeforeSync = await backendClient
      .getDatasetVersions(created.id)
      .then((versions) => versions.find((v) => v.isLatest)?.versionName ?? null);
    expect(
      versionNameBeforeSync,
      'the seeded suite is on a committed version, which is what a sync cuts the next one from',
    ).not.toBeNull();

    const ref: SyncableTestSuiteRef = {
      id: created.id,
      name: created.name,
      projectId: project.id,
      projectName: project.name,
      seededItems: SEEDED_ITEMS.map((item) => ({
        ...item,
        data: { ...item.data },
        assertions: [...item.assertions],
      })),
      idsByKey,
      globalAssertions: [...GLOBAL_ASSERTIONS],
      runsPerItem: RUNS_PER_ITEM,
      passThreshold: PASS_THRESHOLD,
      versionNameBeforeSync,
    };

    await testInfo.attach('opik.syncableTestSuite', {
      body: JSON.stringify(ref, null, 2),
      contentType: 'application/json',
    });

    await use(ref);

    if (!shouldLeaveArtifacts(testInfo)) {
      try {
        await backendClient.deleteDataset(created.id);
      } catch (err) {
        // Never rethrow from teardown: a cleanup failure must not replace the
        // test's own error.
        console.warn(`[syncableTestSuite fixture] delete warning for ${name}:`, err);
      }
    }
  },
});

export { expect } from './otel-span-type-spans.fixture';
