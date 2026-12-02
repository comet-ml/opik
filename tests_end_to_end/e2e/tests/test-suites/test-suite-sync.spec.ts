import { test, expect } from '@e2e/fixtures';
import type { SyncableTestSuiteRef } from '@e2e/fixtures';
import { TestSuiteItemsPage } from '@e2e/pom/test-suite-items.page';
import type { BackendClient, VersionedDatasetItemRef } from '@e2e/core/backend';

/**
 * `TestSuite.sync` — the first SDK entry point that DELETES suite items
 * (OPIK-9492 / opik#9885).
 *
 * `insert` only ever adds. `sync` makes the suite MATCH the list it is given:
 * an item whose `data` is in the list keeps its id (so its experiment history
 * continues), an item whose settings changed is edited in place, and **an item
 * the list omits is deleted**. The plan is computed client-side from
 * `get_items()` and applied in one `POST /datasets/{id}/items/changes`, so an
 * over-wide plan answers 200 and the omitted items' history is gone with them.
 *
 * ## Why it is worth a spec
 *
 * Deletion is irreversible, and the shape of this call invites being run on
 * every CI pass — its own docstring says "it is safe to call on every run, for
 * example to sync test cases kept in a file next to the agent code". Nothing in
 * the estate reaches it: the covered `create-suite-sdk` / `run-suite-sdk`
 * capabilities exercise the version-writing helpers opik#9885 refactored, not
 * `sync`, and the PR's own four Python test files are unit-level. The blast
 * radius is one user's own suite, which is why this is a `@t2-cuj` rather than
 * a smoke test.
 *
 * ## What is asserted
 *
 * One sync over a seeded three-case suite, omitting A, editing B, repeating C
 * unchanged and adding D. Then:
 *
 *  - exactly those three effects, by ID — A gone, D new, B and C still on the
 *    ids they had. "The suite now holds three cases" is satisfied just as well
 *    by a sync that deleted all three and re-added three, which would silently
 *    end every one of their experiment histories.
 *  - the suite-level assertions and execution policy, neither of which the
 *    call supplied, unchanged. `_changed_settings` compares before writing, so
 *    a seed on `DEFAULT_EXECUTION_POLICY` could not tell "left alone" from
 *    "overwritten with the default" — the fixture seeds 2-of-3 for that reason.
 *  - a bystander suite in the same project, untouched. Asserting only that A
 *    disappeared would pass equally well if the change had taken the project's
 *    other suites with it.
 *  - one new version, and its counters and change description. This is the only
 *    record a user has of what a sync did.
 *  - a second, identical sync cutting NO version — the "safe to call on every
 *    run" claim, and the one that stops a CI loop from filling the history.
 *  - `sync(path, global_assertions=[...])` refused with a `ValueError`. The
 *    file form sets the suite settings itself, so accepting both would make
 *    which of two sources won undefined.
 *
 * ## Why these capability keys
 *
 * `test-suites.sync-suite-sdk` is proposed for the SDK semantics: nothing in
 * the area names them. `create-suite-sdk` and `run-suite-sdk` both read
 * `covered: true` and are about creating and running a suite, so filing here
 * would record no coverage while making an irreversible delete read as tested.
 *
 * The UI test carries the EXISTING `test-suites.version-history-view`, which is
 * the tab it actually drives. That key is `covered: false` with a note about
 * the read-only version SHEET (`test-suite-version-records-sidebar.spec.ts`,
 * which already tags it) — so this adds the version LIST's own columns to a key
 * that is already claimed by a spec on the branch, rather than retiring an
 * unanswered question.
 *
 * ## Deterministic
 *
 * No LLM and no run: the suite is never executed, so no judge, no provider key
 * and no scores are involved. Every assertion is over ids, counters and the
 * generated change description, which `SyncPlan.description()` composes from
 * three integers.
 *
 * ## Known intermittency, recorded rather than accommodated
 *
 * On 2.4.4 staging, 2 of ~10 full-file runs had the version row come back with
 * `items_deleted: 2` for this sync. The SDK's own plan was right in both: the
 * change description on the same row read "1 added, 1 updated, 1 deleted", and
 * `SyncPlan.description()` composes that from the very counts it sends as
 * `deleted_ids` — so one delete id went out and the server's derived counter
 * recorded two. It does not settle: polled to 15s it stays wrong, and the final
 * item set is correct (three cases, the right three ids), so what is wrong is
 * the only record a user has of what the sync DID, not what it did.
 *
 * The two tests that read those counters — one at the API, one on the Changes
 * summary cell that renders them — are split out for this reason, so that when
 * it fires the failing test names the counter claim and nothing else. Their
 * assertions are left on the correct triple deliberately: loosening them to
 * `deleted >= 1` would make the spec green over the defect permanently, and
 * `test.fail()` is wrong for a claim that holds most of the time — Playwright
 * reports an unexpected pass as a failure, which is how a real defect becomes
 * noise. Reported for a human decision instead; `retries` is what keeps it from
 * reding the suite in the meantime. Never reproduced in isolation (15+ runs,
 * serial and at four workers), so whatever races is load-dependent and
 * server-side.
 *
 * ## Not covered
 *
 * `sync` from a YAML file (`item_sync._parse` reads it through `pyyaml`, an
 * OPTIONAL SDK dependency, so the branch's reachability would depend on what
 * the bridge's environment resolved — the file CONTRACT is driven through JSON
 * instead); `run_multi_turn_tests` and `simulated_user`, the other two public
 * additions in opik#9885, both of which need a real judge; and a sync that
 * supplies new `global_assertions` inline, which is the half
 * `_changed_settings` writes rather than the half it must leave alone.
 */

/** Items the suite holds right now, by id, with the whole answer pinned. */
async function liveItems(
  backendClient: BackendClient,
  suite: SyncableTestSuiteRef,
): Promise<{ total: number; byId: Map<string, VersionedDatasetItemRef> }> {
  const page = await backendClient.listDatasetItemsAtVersion({ datasetId: suite.id });
  // `total` as well as the rows: a read that returned the right rows plus some
  // it should have excluded is exactly the failure a delete assertion exists to
  // catch, and a `find()` inside the collection would not see it.
  expect(
    page.items,
    'the items endpoint returns as many rows as its own total says',
  ).toHaveLength(page.total);
  return { total: page.total, byId: new Map(page.items.map((item) => [item.id, item])) };
}

/** B's edited form: different assertions and a different description, same data. */
const EDITED_B_ASSERTIONS = [
  'The answer links to the address form.',
  'The answer warns that a change takes one working day.',
];
const EDITED_B_DESCRIPTION = 'B — edited by the sync';

/** D, the case the sync adds. Its data matches nothing the suite holds. */
const ADDED_D = {
  data: { question: 'how do I export my data?' },
  assertions: ['The answer names the export format.'],
  description: 'D — added by the sync',
};

/** What `SyncPlan.description()` composes for one add, one edit and one delete. */
const EXPECTED_CHANGE_DESCRIPTION = 'Synced via SDK: 1 added, 1 updated, 1 deleted';

/**
 * The list the sync is given: B edited, C untouched, D new — and A absent.
 *
 * Built from the fixture's own seed for B and C rather than restated, so the
 * match on `data` cannot drift: `plan_sync` buckets by a sorted JSON dump of
 * `data`, and a spec that spelled B's question a second time would turn a
 * one-character divergence into "the sync deleted B and added a new case",
 * which is a passing-looking answer to a different question.
 */
function syncList(suite: SyncableTestSuiteRef): Array<{
  data: Record<string, unknown>;
  assertions: string[];
  description: string;
}> {
  const seeded = (key: string) => {
    const item = suite.seededItems.find((i) => i.key === key);
    expect(item, `the fixture must seed case ${key}`).toBeDefined();
    return item!;
  };
  const b = seeded('B');
  const c = seeded('C');
  return [
    { data: { ...b.data }, assertions: [...EDITED_B_ASSERTIONS], description: EDITED_B_DESCRIPTION },
    { data: { ...c.data }, assertions: [...c.assertions], description: c.description },
    { data: { ...ADDED_D.data }, assertions: [...ADDED_D.assertions], description: ADDED_D.description },
  ];
}

test.describe('Test suite sync — CUJ', { tag: ['@t2-cuj', '@area:test-suites'] }, () => {
  /** Several bridge round-trips, each of which constructs its own SDK client. */
  test.slow();

  test(
    'sync applies exactly one add, one edit and one delete, and leaves the rest alone',
    { tag: ['@cap:test-suites.sync-suite-sdk'] },
    async ({ syncableTestSuite, bystanderTestSuite, sdkClient, backendClient }) => {
      const before = await test.step('Read the suite as it stands before the sync', async () =>
        liveItems(backendClient, syncableTestSuite));

      await test.step('The three seeded ids are the ones the suite holds (precondition)', async () => {
        // Every claim below is "this id survived" or "this id is gone", so the
        // ids have to be the suite's own rather than the fixture's idea of
        // them. A seed whose ids had drifted would make the delete assertion
        // pass against an item nothing had tried to delete.
        expect(
          [...before.byId.keys()].sort(),
          'the suite holds exactly the three seeded cases',
        ).toEqual(Object.values(syncableTestSuite.idsByKey).sort());
      });

      const synced = await test.step('Sync the list: B edited, C unchanged, D added, A omitted', async () => {
        const answer = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: syncList(syncableTestSuite),
        });
        expect(
          answer.error_type,
          'the sync must return, not raise — a refusal here is the subject of the last test',
        ).toBeNull();
        expect(answer.suite_id, 'the sync acted on the seeded suite').toBe(syncableTestSuite.id);
        return answer;
      });

      const after = await test.step('Read the suite back', async () =>
        liveItems(backendClient, syncableTestSuite));

      await test.step('A is gone, D is new, and B and C kept the ids they had', async () => {
        // Asserted as the whole id SET, not as three membership checks. Three
        // checks would each pass against a sync that had deleted all three
        // cases and re-added three with the same data: the suite would hold
        // three items with the right questions, and every one of their
        // experiment histories would have ended. The set names which ids.
        const aId = syncableTestSuite.idsByKey.A;
        const bId = syncableTestSuite.idsByKey.B;
        const cId = syncableTestSuite.idsByKey.C;

        expect(after.total, 'the suite holds exactly the three cases the list named').toBe(3);
        expect(
          after.byId.has(aId),
          `A (${aId}) was omitted from the list, so the sync must have deleted it`,
        ).toBe(false);
        expect(
          [...after.byId.keys()].filter((id) => id === bId || id === cId).sort(),
          'B and C kept their ids — a matched item is edited in place, which is what keeps its ' +
            'experiment history',
        ).toEqual([bId, cId].sort());

        const newIds = [...after.byId.keys()].filter(
          (id) => id !== bId && id !== cId,
        );
        expect(newIds, 'exactly one case is new, and it is D').toHaveLength(1);
        expect(
          after.byId.get(newIds[0])!.data,
          "the new case carries D's data",
        ).toEqual(ADDED_D.data);
      });

      await test.step("B carries the edited assertions and description; C carries neither", async () => {
        // The edit and the no-op in one step, because each is the other's
        // control: a sync that rewrote every matched item would give C the
        // edit too, and one that rewrote none would leave B unedited. Both
        // halves of B's payload are asserted — `edit_payload` sends
        // `description` and `evaluators` together, so a build that dropped one
        // would still look right on the other.
        const b = after.byId.get(syncableTestSuite.idsByKey.B)!;
        expect(
          b.assertionNames,
          "B's assertions are the edited list, in order",
        ).toEqual(EDITED_B_ASSERTIONS);
        expect(b.description, "B's description is the edited one").toBe(EDITED_B_DESCRIPTION);

        const seededC = syncableTestSuite.seededItems.find((i) => i.key === 'C')!;
        const c = after.byId.get(syncableTestSuite.idsByKey.C)!;
        expect(
          c.assertionNames,
          'C was repeated unchanged, so nothing about it may have moved',
        ).toEqual(seededC.assertions);
        expect(c.description, "C's description is untouched").toBe(seededC.description);
      });

      await test.step('The suite-level assertions and policy are untouched', async () => {
        // The sync supplied neither, so neither may change. The fixture seeds a
        // NON-default policy (2 of 3) precisely so this can fail: on
        // DEFAULT_EXECUTION_POLICY, "left alone" and "overwritten with the
        // default" are the same row.
        expect(
          synced.global_assertions,
          'the suite-level assertions are what the suite was created with',
        ).toEqual(syncableTestSuite.globalAssertions);
        expect(
          { runsPerItem: synced.runs_per_item, passThreshold: synced.pass_threshold },
          'the suite-level execution policy is what the suite was created with',
        ).toEqual({
          runsPerItem: syncableTestSuite.runsPerItem,
          passThreshold: syncableTestSuite.passThreshold,
        });
      });

      await test.step('The bystander suite in the same project is intact', async () => {
        // "A disappeared" would be satisfied just as well by a change that
        // took every suite in the project. Read by id, which is the only read
        // that can tell a surviving suite from one a listing happened not to
        // return.
        const items = await backendClient.getTestSuiteItems(bystanderTestSuite.id);
        expect(
          items,
          `the bystander suite ${bystanderTestSuite.name} still holds its own case — the sync ` +
            'deletes within one suite, not across a project',
        ).toHaveLength(1);
      });
    },
  );

  test(
    'the sync cuts one version that records what it did, and a repeat cuts none',
    { tag: ['@cap:test-suites.sync-suite-sdk'] },
    async ({ syncableTestSuite, sdkClient, backendClient }) => {
      const versionsBefore = await test.step('Count the versions the seed left', async () =>
        backendClient.getDatasetVersions(syncableTestSuite.id));

      const list = syncList(syncableTestSuite);

      const firstSync = await test.step('Sync once', async () => {
        const answer = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: list,
        });
        expect(answer.error_type, 'the sync must return, not raise').toBeNull();
        return answer;
      });

      const afterFirst = await test.step(
        'Exactly one new version, and it is the latest',
        async () => {
          const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
          expect(
            versions,
            'a sync with changes to apply cuts exactly one version, however many items it ' +
              'touched — the add, the edit and the delete go in one changes call',
          ).toHaveLength(versionsBefore.length + 1);
          const latest = versions.filter((v) => v.isLatest);
          expect(latest, 'exactly one version is flagged latest').toHaveLength(1);
          expect(
            latest[0].versionName,
            "the suite reports the version the sync cut as its current one",
          ).toBe(firstSync.version_name);
          expect(
            latest[0].versionName,
            'the version the sync cut is not the one the seed left',
          ).not.toBe(syncableTestSuite.versionNameBeforeSync);
          return latest[0];
        },
      );

      await test.step('It holds the three cases, and its note says what the sync did', async () => {
        // The note is the human-readable record and `SyncPlan.description()`
        // composes it from the very counts the SDK sends as `deleted_ids` and
        // friends — so it is also the evidence that the PLAN was right, which
        // is what makes the counter test below a claim about the server's own
        // arithmetic rather than about the sync.
        expect(
          afterFirst.itemsTotal,
          'the version holds the three cases the list named',
        ).toBe(3);
        expect(
          afterFirst.changeDescription,
          'SyncPlan.description() composes the note from the counts the sync sent, so this is ' +
            'what a user reads in the Version note column',
        ).toBe(EXPECTED_CHANGE_DESCRIPTION);
      });

      await test.step('Syncing the same list again cuts no version at all', async () => {
        // The "safe to call on every run" claim, and the one that decides
        // whether a CI loop fills the version history with no-ops. `plan_sync`
        // has to find nothing to do AND `_changed_settings` has to report no
        // change, since neither is supplied here.
        const repeat = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: list,
        });
        expect(repeat.error_type, 'the repeat sync must return, not raise').toBeNull();
        expect(
          repeat.version_name,
          'the suite is still on the version the first sync cut',
        ).toBe(firstSync.version_name);

        const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
        expect(
          versions,
          'a sync with nothing to apply returns before writing anything',
        ).toHaveLength(versionsBefore.length + 1);
      });
    },
  );

  test(
    "the version's own counters record the split as one add, one edit and one delete",
    { tag: ['@cap:test-suites.sync-suite-sdk'] },
    async ({ syncableTestSuite, sdkClient, backendClient }) => {
      // QA, 2.4.4 staging: this claim is the unreliable one, which is why it is
      // a test of its own rather than a step in the version test above — when
      // it fires, what failed is unambiguous.
      //
      // Under load the version row comes back with `items_deleted: 2` for a
      // sync that deleted one case. Localised to the server's derived counters
      // and NOT to the sync: on the same row the change description reads
      // "1 added, 1 updated, 1 deleted" (composed from the ids the SDK actually
      // sent), the version's item set is the right three ids, and `items_total`
      // is 3 — so the plan went out correct and only the counter is wrong. The
      // SEED version shows the same class of error on the way in, reporting
      // `items_added: 0` for an insert of three cases in some runs and 3 in
      // others, which is a second witness that these counters and not this call
      // are at fault.
      //
      // Deliberately NOT `test.fail()`. It is intermittent — 3 of 4 runs with
      // neighbouring specs alongside, 0 of 15+ in isolation, and it does not
      // settle (polled to 15s) — so marking it would turn every healthy run
      // into an "Expected to fail, but passed" failure, which is how a real
      // defect becomes noise. Left asserting the correct triple and reported
      // for a human instead; see the note at the top of this file.
      await test.step('Sync once', async () => {
        const answer = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: syncList(syncableTestSuite),
        });
        expect(answer.error_type, 'the sync must return, not raise').toBeNull();
      });

      await test.step('The latest version counts one of each', async () => {
        const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
        const latest = versions.filter((v) => v.isLatest);
        expect(latest, 'exactly one version is flagged latest').toHaveLength(1);
        // Asserted as the exact triple rather than three separate numbers, so
        // a plan that deleted two and added two fails on the triple even
        // though "something was deleted" would hold.
        expect(
          {
            added: latest[0].itemsAdded,
            modified: latest[0].itemsModified,
            deleted: latest[0].itemsDeleted,
          },
          'one added (D), one modified (B), one deleted (A)',
        ).toEqual({ added: 1, modified: 1, deleted: 1 });
      });
    },
  );

  test(
    'a sync file together with inline suite settings is refused',
    { tag: ['@cap:test-suites.sync-suite-sdk'] },
    async ({ syncableTestSuite, sdkClient, backendClient }) => {
      const versionsBefore = await backendClient.getDatasetVersions(syncableTestSuite.id);

      const refused = await test.step('Sync from a file AND pass global_assertions', async () => {
        // The file form sets the suite settings itself, so accepting both
        // would leave which source won undefined. `expect_error` is what lets
        // the refusal be the assertion rather than arrive as a 500 from the
        // bridge; see the route.
        return sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          sync_file: { items: syncList(syncableTestSuite) },
          global_assertions: ['An assertion the file never asked for.'],
          expect_error: true,
        });
      });

      await test.step('It raised a ValueError naming the conflict', async () => {
        // The TYPE is the claim: a `ValueError` is the SDK refusing an
        // argument combination, where a `TypeError` or an `ImportError` would
        // mean the call had got further than it should and broken for another
        // reason entirely. The message is asserted too, so a build that
        // started refusing the file form outright — also a ValueError — fails.
        expect(
          refused.error_type,
          'sync refuses a file path together with inline global settings',
        ).toBe('ValueError');
        expect(
          refused.error_message ?? '',
          'the message names what it refused',
        ).toContain('global_assertions');
      });

      await test.step('Nothing was written', async () => {
        // The refusal has to come BEFORE the plan is applied. A build that
        // raised after writing would satisfy the assertion above and still
        // have deleted A.
        const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
        expect(
          versions.map((v) => v.versionName),
          'a refused sync cuts no version',
        ).toEqual(versionsBefore.map((v) => v.versionName));
        const live = await liveItems(backendClient, syncableTestSuite);
        expect(
          [...live.byId.keys()].sort(),
          'a refused sync deletes nothing — the three seeded cases are all still here',
        ).toEqual(Object.values(syncableTestSuite.idsByKey).sort());
      });
    },
  );

  test(
    "the Version history tab lists the sync's version with the note the SDK generated",
    { tag: ['@cap:test-suites.version-history-view'] },
    async ({ syncableTestSuite, sdkClient, backendClient, page }) => {
      const cut = await test.step('Sync, and read the version it cut off the API first', async () => {
        // A UI assertion over a sync that did not land as expected is a test
        // that cannot fail — the row would simply never say what was looked
        // for, and the wait would be indistinguishable from a rendering bug.
        // Pinning the version at the API first means a failure here names the
        // sync and a failure below names the page.
        const answer = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: syncList(syncableTestSuite),
        });
        expect(answer.error_type, 'the sync must return, not raise').toBeNull();

        const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
        const latest = versions.filter((v) => v.isLatest);
        expect(latest, 'exactly one version is flagged latest').toHaveLength(1);
        // The note and the item total, not the added/modified/deleted
        // counters: those are wrong on this build and have a test of their own
        // (see the "Known intermittency" note at the top of this file). Pinning
        // them here would make this test fail for that defect rather than for
        // anything about the page.
        expect(
          { total: latest[0].itemsTotal, note: latest[0].changeDescription },
          'the version the page is about to be read for is the one the sync cut',
        ).toEqual({ total: 3, note: EXPECTED_CHANGE_DESCRIPTION });
        return { versionName: latest[0].versionName, total: versions.length };
      });

      const items = new TestSuiteItemsPage(page, syncableTestSuite.projectId, syncableTestSuite.id);

      await test.step('Open the suite and its Version history tab', async () => {
        await items.goto();
        await items.waitForReady();
        await items.openVersionHistory();
        await expect(
          items.versionHistoryRows,
          `the tab lists every version the suite has (${cut.total})`,
        ).toHaveCount(cut.total);
      });

      await test.step("The sync's row is there and is addressable", async () => {
        const row = items.versionHistoryRow(cut.versionName);
        await expect(row, `exactly one ${cut.versionName} row`).toHaveCount(1);
      });

      await test.step('Its Version note is the sentence the SDK generated', async () => {
        // The generated note is the whole record of what a sync did, and a
        // human reading this column is the only person who will ever see it.
        // Asserted exactly: "Synced via SDK: 1 added, 1 updated, 1 deleted"
        // must not pass for a note that merely mentions a sync.
        await expect(
          items.versionNote(cut.versionName),
          `the ${cut.versionName} row's Version note is the generated change description`,
        ).toHaveText(EXPECTED_CHANGE_DESCRIPTION);
      });

      await test.step('The seed version beside it still says what IT did', async () => {
        // The control. A column wired to the latest row, or to a constant,
        // would render the sync's note on every row — and the seed's version
        // was cut by an insert, which composes no note at all.
        const seedVersion = syncableTestSuite.versionNameBeforeSync;
        expect(seedVersion, 'the fixture recorded the version it left').not.toBeNull();
        await expect(
          items.versionNote(seedVersion!).getByText(EXPECTED_CHANGE_DESCRIPTION, { exact: true }),
          `the ${seedVersion} row must not carry the sync's note — it was cut by an insert`,
        ).toHaveCount(0);
      });
    },
  );

  test(
    "the sync's row renders a + 1 / ~ 1 − 1 Changes summary",
    { tag: ['@cap:test-suites.version-history-view'] },
    async ({ syncableTestSuite, sdkClient, backendClient, page }) => {
      // QA, 2.4.4 staging: intermittently wrong for the same product reason as
      // "the version's own counters record the split..." above, and left
      // unmarked for the same reason — the cell renders
      // `items_added`/`items_modified`/`items_deleted` straight off the version
      // row, so a deleted count the server derived as 2 reaches a user as a
      // "− 2" tag.
      //
      // Its own test because this is the only place the split is visible to a
      // user at all: "Item count" cannot tell a sync that added one case from
      // one that added two and deleted one, which is exactly the difference
      // between a correct sync and an over-wide one.
      const versionName = await test.step('Sync, and name the version it cut', async () => {
        const answer = await sdkClient.python.syncTestSuite({
          suite_name: syncableTestSuite.name,
          project_name: syncableTestSuite.projectName,
          items: syncList(syncableTestSuite),
        });
        expect(answer.error_type, 'the sync must return, not raise').toBeNull();
        const versions = await backendClient.getDatasetVersions(syncableTestSuite.id);
        const latest = versions.filter((v) => v.isLatest);
        expect(latest, 'exactly one version is flagged latest').toHaveLength(1);
        return latest[0].versionName;
      });

      const items = new TestSuiteItemsPage(page, syncableTestSuite.projectId, syncableTestSuite.id);

      await test.step('Open the Version history tab', async () => {
        await items.goto();
        await items.waitForReady();
        await items.openVersionHistory();
      });

      await test.step('Each of the three tags renders exactly once', async () => {
        // Each tag individually, so a cell that rendered an extra one — a
        // delete count that leaked in from another version, say — fails as
        // loudly as one that lost a tag.
        const summary = items.versionChangeSummary(versionName);
        await expect(summary, 'exactly one Changes summary cell').toHaveCount(1);
        for (const tag of ['+ 1', '~ 1', '− 1']) {
          await expect(
            summary.getByText(tag, { exact: true }),
            `the ${versionName} row renders the "${tag}" tag — note the deleted tag uses ` +
              'U+2212 MINUS SIGN, not an ASCII hyphen',
          ).toHaveCount(1);
        }
      });
    },
  );
});
