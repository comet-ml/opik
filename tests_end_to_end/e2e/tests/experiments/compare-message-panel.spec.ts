import {
  test,
  expect,
  DATASET_CONVERSATION,
  OUTPUT_TEXT,
  OUTPUT_SIBLINGS,
  EXPECTED_DATASET_REMAINING_LINES,
  EXPECTED_OUTPUT_KEYS_HINT,
} from '@e2e/fixtures';
import { CompareExperimentsPage } from '@e2e/pom/compare-experiments.page';

/**
 * The compare row-detail panel renders a conversation as message bubbles, and
 * keeps the keys that are NOT part of one beside it (opik#8547, OPIK-7965).
 *
 * Two pure functions decide this, per key: `partitionMessageFields` splits the
 * selected dataset columns and `splitOutputForMessages` splits the output.
 * Every way they can be wrong is silent. The viewer renders message
 * descriptors, so a column handed to it that it does not recognise simply does
 * not appear — and an `expected` answer or a `retrieval_score` missing from the
 * panel looks exactly like an item that never had one. The earlier version of
 * this routing dropped precisely that: a selection mixing a conversation with
 * scalar columns rendered the conversation alone.
 *
 * `experiments-compare.spec.ts` already opens this panel, but it asserts with
 * `toContainText` over a whole section — which passes whether the payload
 * rendered as bubbles or as JSON, and whether or not a key disappeared. So this
 * asserts the WHOLE of each answer: the roles in order, each bubble's text
 * joined to its own role, the dataset column's leftover block line by line, and
 * the experiment column's hidden-keys hint as one sentence — so a key that was
 * dropped and a key that leaked in both fail.
 *
 * The experiment column's half MOVED in opik#9888 (OPIK-9447). It used to render
 * the output keys the conversation does not show as a YAML block beneath it,
 * which read as part of the answer; the block is gone and those keys are now
 * NAMED in a hint pointing at the raw view, where they stay reachable. The
 * property this spec protects is unchanged — no selected key is silently
 * dropped — so the assertion that used to read `panelRemainingKeyLines` for that
 * column now reads the hint, and asserts the block's absence outright beside it.
 * The DATASET column's own leftover block was not touched and is still asserted
 * line by line.
 *
 * Deterministic by construction: fixed strings seeded over REST, no model
 * output and no wall clock.
 */
test.describe('Experiment compare — conversation beside its sibling keys', { tag: ['@t2-cuj', '@area:experiments'] }, () => {
  /**
   * Same 120s budget and same reason as `experiment-compare-image-output.spec.ts`:
   * the fixture waits for the seeded experiment to become queryable on the
   * compare API, which does not fit the 90s default.
   */
  test.slow();

  test(
    'the conversation renders as bubbles and no selected key is dropped',
    { tag: ['@cap:experiments.compare-row-detail'] },
    async ({ experimentMessagePanel, page }) => {
      const seed = experimentMessagePanel;
      const compare = new CompareExperimentsPage(page, seed.projectId, seed.datasetId, [
        seed.experimentId,
      ]);

      await test.step('Open the row detail panel for the mixed-shape item', async () => {
        await compare.gotoResults();
        await compare.waitForResultsReady();
        await compare.openRowPanel(seed.datasetItemId);
      });

      await test.step('The dataset column renders its conversation role by role', async () => {
        // In order, and the whole list: the viewer this replaced collapsed a
        // conversation to its last user message, which a `toContainText` on the
        // user text would still pass.
        expect(
          await compare.panelMessageRoles('dataset'),
          'the roles the dataset column rendered',
        ).toEqual(['System', 'User']);

        for (const message of DATASET_CONVERSATION) {
          const role = message.role === 'system' ? 'System' : 'User';
          expect(
            await compare.panelMessageText('dataset', role),
            `the ${role} bubble's text`,
          ).toBe(message.content);
        }
      });

      await test.step('Both non-conversation dataset columns survive beneath it', async () => {
        // The whole block, not a containment check per key: a partition that
        // also handed `messages` to this viewer would leak the conversation
        // back in here, and that is as wrong as dropping a column.
        expect(
          await compare.panelRemainingKeyLines('dataset'),
          'the leftover dataset columns the panel rendered',
        ).toEqual(EXPECTED_DATASET_REMAINING_LINES);
      });

      await test.step('The output renders as one Assistant bubble', async () => {
        expect(
          await compare.panelMessageRoles({ experimentName: seed.experimentName }),
          'the roles the experiment column rendered',
        ).toEqual(['Assistant']);
        expect(
          await compare.panelMessageText({ experimentName: seed.experimentName }, 'Assistant'),
          "the Assistant bubble's text",
        ).toBe(OUTPUT_TEXT);
      });

      await test.step('Every sibling key of `output` is named, and `output` is not named at all', async () => {
        // The WHOLE sentence, read off the hint's container element. The same
        // claim the line-by-line block assertion used to make, against the
        // rendering that replaced it: a sibling key missing here is a key the
        // reader of this panel would never learn is in the payload, and a hint
        // naming `output` would be pointing at the text of its own bubble.
        expect(
          await compare.panelHiddenKeysHint({ experimentName: seed.experimentName }),
          'the hidden-keys hint under the experiment column\'s conversation',
        ).toBe(EXPECTED_OUTPUT_KEYS_HINT);
      });

      await test.step('The experiment column renders no leftover block beneath its bubble', async () => {
        // The half that pins the old block to being GONE rather than merely
        // unasserted. Without it a build that both rendered the block and added
        // the hint would satisfy every other assertion here — and that build is
        // precisely what opik#9888 set out to change.
        await expect(
          compare.panelCodeLines({ experimentName: seed.experimentName }),
          'the experiment column must name its hidden output keys instead of rendering them',
        ).toHaveCount(0);
      });

      await test.step('The raw view still reaches every key the hint named', async () => {
        // A hint pointing at a raw view that does not carry the key would be
        // worse than no hint, so the pointer is followed rather than trusted.
        await compare.showPanelRawOutput({ experimentName: seed.experimentName });
        const raw = (
          await compare.panelRemainingKeyLines({ experimentName: seed.experimentName })
        ).join('\n');
        for (const key of Object.keys(OUTPUT_SIBLINGS)) {
          expect(raw, `the raw view shows the hidden key \`${key}\``).toContain(key);
        }
        expect(raw, 'the raw view also still shows the output the bubble rendered').toContain(
          OUTPUT_TEXT,
        );
        // And the hint does not repeat itself inside the view it points at.
        await compare.expectPanelNoHiddenKeysHint({ experimentName: seed.experimentName });
      });
    },
  );
});
