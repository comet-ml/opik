import {
  test,
  expect,
  SUITE_TASK_INPUT,
  SUITE_TASK_RESULT,
  SUITE_HIDDEN_KEYS_HINT,
  BARE_ARRAY_TASK_INPUT,
  BARE_ARRAY_TASK_RESULT,
} from '@e2e/fixtures';
import { SuiteExperimentPanelPage } from '@e2e/pom/suite-experiment-panel.page';

/**
 * The evaluation-suite item sidebar renders a run's task result as a
 * conversation, and names the output keys it does not show (opik#9888,
 * OPIK-9447).
 *
 * This sidebar never got the messages view OPIK-7965 gave the compare panel: it
 * showed raw YAML. The new branch in `ExperimentRunOutput` reads the
 * conversation out of the `{ input, output }` wrapper the SDK stores a
 * test-suite run as, after media extraction so both halves share one placeholder
 * numbering, and keeps the JSON viewer for anything that is not a conversation.
 *
 * Every way it can be wrong is silent. A wrapper that is not unwrapped renders
 * as JSON that looks perfectly fine; a key dropped from the hint looks exactly
 * like an output that never had one; and a hint that names keys the output does
 * not carry reads as information rather than as the fabrication it would be. So
 * the assertions are the WHOLE answer each time — the whole role list, the whole
 * hint sentence, and the raw-line count in BOTH columns, so an empty run column
 * fails as scoping rather than passing as emptiness.
 *
 * Why this is not already covered by `suite-item-sidebar-run-media.spec.ts`,
 * which claims the same capability: that spec seeds the UNWRAPPED
 * `{ output: '<string>' }`, on which `outputRendersAsMessages(wrapper.output)`
 * is false for a string — so it renders in the raw highlighter and never enters
 * this branch at all. Its own coverage (per-run media pairing) is untouched by
 * this PR and still passes; the two seeds are deliberately different shapes.
 *
 * Deterministic by construction: fixed strings seeded over REST, read back
 * server-side before any browser opens. No model output and no wall clock.
 */
test.describe(
  'Evaluation-suite item sidebar — the task result as a conversation',
  { tag: ['@t2-cuj', '@area:experiments'] },
  () => {
    /** Same 120s seed budget and same reason as the other suite-sidebar specs. */
    test.slow();

    test(
      'the run column renders the conversation and names the keys it leaves out',
      { tag: ['@cap:experiments.suite-item-sidebar'] },
      async ({ suiteSidebarConversation, project, page }) => {
        const seed = suiteSidebarConversation;
        const panel = new SuiteExperimentPanelPage(page, project.id, seed.singleRun.datasetId, [
          seed.singleRun.experimentId,
        ]);
        const runColumn = { experimentName: seed.singleRun.experimentName };

        await test.step('Open the item whose result carries three sibling keys', async () => {
          await panel.gotoItemRow(seed.conversation.datasetItemId);
        });

        await test.step('The wrapper renders as a two-turn conversation', async () => {
          // The whole list, in order. The task input lives inside the wrapper's
          // `input`, which the pre-PR sidebar never looked at — so a build that
          // unwrapped only the result would render the Assistant bubble alone
          // and satisfy any assertion made about that bubble on its own.
          expect(
            await panel.messageRoles(runColumn),
            'the roles the run column rendered',
          ).toEqual(['User', 'Assistant']);

          expect(
            await panel.messageText(runColumn, 'User'),
            "the User bubble's text, which comes from inside the wrapper's `input`",
          ).toBe(SUITE_TASK_INPUT);
          expect(
            await panel.messageText(runColumn, 'Assistant'),
            "the Assistant bubble's text, which is the task's own result",
          ).toBe(SUITE_TASK_RESULT);
        });

        await test.step('The run column holds no raw JSON, while Item context still does', async () => {
          // Half of this is the claim that the old raw rendering is gone; the
          // other half is what keeps that zero honest. A sidebar that failed to
          // load its row at all would also show zero lines in the run column,
          // and would pass a one-sided check forever.
          await expect(
            panel.rawLines(runColumn),
            'the run column must render the conversation instead of raw JSON lines',
          ).toHaveCount(0);

          const contextLines = await panel.readRawLines('context');
          expect(
            contextLines.length,
            'the Item context pane renders the dataset item as YAML, so its own raw lines are ' +
              "what prove the run column's zero is scoping rather than an unloaded panel",
          ).toBeGreaterThan(0);
          // And it is the dataset item's data, not the run's, so the two panes
          // cannot have been measured as the same element.
          expect(
            contextLines.join('\n'),
            'the Item context pane shows the dataset item it was seeded with',
          ).toContain(SUITE_TASK_INPUT);
        });

        await test.step('The hint names exactly the keys the conversation does not show', async () => {
          // The whole sentence, read off the container element. Asserted as one
          // string so that a key dropped and a key leaked in BOTH fail: the keys
          // are what a reader of this panel would otherwise never learn are in
          // the payload, and a hint listing one that is not there is as wrong as
          // one missing a key that is.
          expect(
            await panel.readHiddenKeysHint(runColumn),
            'the hidden-keys hint under the conversation',
          ).toBe(SUITE_HIDDEN_KEYS_HINT);
        });
      },
    );

    test(
      'a result stored as a bare message array raises no hidden-keys hint',
      { tag: ['@cap:experiments.suite-item-sidebar'] },
      async ({ suiteSidebarConversation, project, page }) => {
        // What the last push to this PR fixed. `getHiddenOutputKeys` runs lodash
        // `omit` over the result to work out what the conversation leaves out,
        // and `omit` over an ARRAY returns an object keyed "0", "1", … — so a
        // result stored as `[{ role, content }]` produced a hint naming index
        // positions as though they were output fields. `outputRendersAsMessages`
        // has unit coverage of the pure function; what it cannot see is the hint
        // rendering, which is the half a reader of the panel actually meets.
        const seed = suiteSidebarConversation;
        const panel = new SuiteExperimentPanelPage(page, project.id, seed.singleRun.datasetId, [
          seed.singleRun.experimentId,
        ]);
        const runColumn = { experimentName: seed.singleRun.experimentName };

        await test.step('Open the item whose result is a bare message array', async () => {
          await panel.gotoItemRow(seed.bareArray.datasetItemId);
        });

        await test.step('The array renders as the conversation it is', async () => {
          expect(
            await panel.messageRoles(runColumn),
            'the roles the run column rendered for an array-shaped result',
          ).toEqual(['User', 'Assistant']);
          expect(
            await panel.messageText(runColumn, 'User'),
            "the User bubble's text",
          ).toBe(BARE_ARRAY_TASK_INPUT);
          expect(
            await panel.messageText(runColumn, 'Assistant'),
            "the Assistant bubble's text, which is the array's one message",
          ).toBe(BARE_ARRAY_TASK_RESULT);
        });

        await test.step('No hidden-keys hint renders at all', async () => {
          // Not "no hint naming 0": a hint in ANY shape is wrong here, because
          // an array has no keys of its own for the conversation to leave out.
          await panel.expectNoHiddenKeysHint(runColumn);
        });
      },
    );
  },
);
