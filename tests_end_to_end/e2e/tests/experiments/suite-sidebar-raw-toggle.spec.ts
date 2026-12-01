import {
  test,
  expect,
  SUITE_TASK_INPUT,
  SUITE_TASK_RESULT,
  SUITE_OUTPUT_SIBLINGS,
  SUITE_HIDDEN_OUTPUT_KEYS,
  SUITE_HIDDEN_KEYS_HINT,
  TWO_RUN_TASK_RESULTS,
} from '@e2e/fixtures';
import { SuiteExperimentPanelPage } from '@e2e/pom/suite-experiment-panel.page';
import { startRecordingToasts, readRecordedToasts } from '@e2e/pom/toast-recorder';

/**
 * The evaluation-suite sidebar's raw toggle, the item it belongs to, and what
 * its copy control yields (opik#9888, OPIK-9447).
 *
 * Two properties a reviewer cannot check by looking, which is why they are
 * asserted here rather than left to the eye.
 *
 * `rawOutputItemId` is held in `ExperimentRunOutput`, a component React keeps
 * MOUNTED while the item underneath it changes — the sidebar swaps rows in
 * place, and `MultiRunTabs` swaps runs in place. A plain boolean there would
 * open every following row and every following run in raw mode, and that
 * regression renders as a panel that simply looks raw, with nothing to point at.
 * So the mode is driven across a row step and across a run switch, and the
 * assertion each time is that the NEW item opened in the conversation view while
 * the one left behind kept its own mode.
 *
 * The copy half is the same shape. A test-suite run is stored as the SDK's
 * `{ input, output }` wrapper, and copying the wrapper instead of the task
 * result produces a payload that pastes and parses perfectly and is simply
 * wrong — nobody reading it would know. So the clipboard is parsed and compared
 * to the whole seeded result, with the absence of the wrapper's `input` stated
 * outright beside it.
 *
 * Deterministic by construction: fixed strings seeded over REST and read back
 * server-side before any browser opens. No model output and no wall clock.
 */
test.describe(
  'Evaluation-suite item sidebar — raw toggle and copy',
  { tag: ['@t2-cuj', '@area:experiments'] },
  () => {
    /** Same 120s seed budget and same reason as the other suite-sidebar specs. */
    test.slow();

    test(
      'the raw view shows the whole wrapper, and the mode stays with its own row',
      { tag: ['@cap:experiments.suite-item-sidebar'] },
      async ({ suiteSidebarConversation, project, page }) => {
        const seed = suiteSidebarConversation;
        const panel = new SuiteExperimentPanelPage(page, project.id, seed.singleRun.datasetId, [
          seed.singleRun.experimentId,
        ]);
        const runColumn = { experimentName: seed.singleRun.experimentName };

        await test.step('Open the conversation item in its default view', async () => {
          await panel.gotoItemRow(seed.conversation.datasetItemId);
          await panel.expectMessagesMode(runColumn);
        });

        await test.step('The raw view reaches everything the conversation leaves out', async () => {
          await panel.showRawOutput(runColumn);

          const lines = (await panel.readRawLines(runColumn)).join('\n');
          // The wrapper's own `input` key, which is what separates the raw view
          // from the conversation: the messages view renders the task input as a
          // bubble and never names the key it came from, so finding `input:`
          // here is how the raw view is pinned to being the WRAPPER rather than
          // a re-render of the result.
          expect(lines, 'the raw view shows the wrapper, including its `input` key').toContain(
            'input:',
          );
          expect(lines, 'the raw view shows the task input').toContain(SUITE_TASK_INPUT);
          expect(lines, 'the raw view shows the task result').toContain(SUITE_TASK_RESULT);
          // Each key the hint said to come here for. This is the half that makes
          // the hint truthful rather than merely present — a hint pointing at a
          // raw view that does not carry the key is worse than no hint.
          for (const key of SUITE_HIDDEN_OUTPUT_KEYS) {
            expect(lines, `the raw view shows the hidden key \`${key}\``).toContain(key);
          }
          // And the hint itself is gone with the bubbles: it points AT this
          // view, so rendering it here would be telling the reader to go where
          // they already are.
          await panel.expectNoHiddenKeysHint(runColumn);
        });

        const stepped = await test.step('A neighbouring row opens in the conversation view', async () => {
          const step = await panel.stepToNeighbourRow();
          // Which neighbour is the backend's to choose, so the claim is made
          // about the SET: a seeded row of this suite, and not the one just left
          // in raw mode. Every row here is run exactly once, so whichever it is,
          // the sidebar renders the same tree and the mode question is the only
          // variable left.
          expect(
            seed.singleRun.items.map((item) => item.datasetItemId),
            `stepping landed on row ${step.rowId}, which is not one of this suite's`,
          ).toContain(step.rowId);
          expect(
            step.rowId,
            'stepping must land on a row other than the one left in raw mode',
          ).not.toBe(seed.conversation.datasetItemId);
          // The assertion the per-item scoping is about. A boolean raw flag
          // would have carried the raw view onto this row, and the panel would
          // look entirely normal doing it.
          await panel.expectMessagesMode(runColumn);
          return step;
        });

        await test.step('Stepping back finds the first row still in raw mode', async () => {
          await panel.stepBackToRow(seed.conversation.datasetItemId, stepped.direction);
          // Remembered, not reset: the mode belongs to the item, and the item is
          // the one being returned to.
          await panel.expectRawMode(runColumn);
        });

        await test.step('The toggle flips back, bringing the conversation and its hint', async () => {
          await panel.showAsMessages(runColumn);
          expect(
            await panel.messageRoles(runColumn),
            'the roles the run column rendered after toggling back',
          ).toEqual(['User', 'Assistant']);
          expect(
            await panel.readHiddenKeysHint(runColumn),
            'the hidden-keys hint after toggling back',
          ).toBe(SUITE_HIDDEN_KEYS_HINT);
        });
      },
    );

    test(
      'the raw mode stays with its own run when the run tabs change',
      { tag: ['@cap:experiments.suite-item-sidebar'] },
      async ({ suiteSidebarConversation, project, page }) => {
        const seed = suiteSidebarConversation;
        const panel = new SuiteExperimentPanelPage(page, project.id, seed.multiRun.datasetId, [
          seed.multiRun.experimentId,
        ]);
        const runColumn = { experimentName: seed.multiRun.experimentName };

        await test.step('Open the item that was run twice', async () => {
          await panel.gotoItemRow(seed.twoRuns.datasetItemId);
          // Exactly two. One would mean the sidebar collapsed the runs (which
          // the fixture has already ruled out server-side); three would mean it
          // invented one — and either way the run axis below would be asserting
          // about a panel that is not the one under test.
          await expect(panel.runTabs, 'run tabs for an item run twice').toHaveCount(
            seed.twoRuns.runs.length,
          );
        });

        /**
         * Which seeded result the FIRST tab turned out to be showing.
         *
         * Resolved from the rendered text rather than assumed from the tab
         * index, for the reason `suite-item-sidebar-run-media.spec.ts` gives:
         * `SingleExperimentSection` orders the tabs by its experiment items'
         * `created_at`, and two runs written in one batch share it — so which
         * seeded run lands at Run 1 is the backend's to choose and is no part of
         * what this spec is about. Pinning it makes the test fail for a reason
         * that has nothing to do with the raw mode, which is what it did on the
         * first run of this spec.
         */
        let firstTabResult = '';
        /** The run the first tab is NOT showing, which the other tab owes. */
        const otherResult = (): string =>
          TWO_RUN_TASK_RESULTS.find((result) => result !== firstTabResult) as string;

        await test.step('Put the first tab into the raw view', async () => {
          await panel.selectRunTab(0, () => panel.expectMessagesMode(runColumn));
          firstTabResult = await panel.messageText(runColumn, 'Assistant');
          // Asserted, not defaulted: a tab whose text belongs to NEITHER seeded
          // run is a real failure, and letting it through here would surface two
          // steps later as a confusing mismatch instead of naming it.
          expect(
            TWO_RUN_TASK_RESULTS,
            `the result Run 1 rendered (${JSON.stringify(firstTabResult)}) must be one of the ` +
              'two the item was seeded with',
          ).toContain(firstTabResult);
          await panel.showRawOutput(runColumn);
        });

        await test.step('The other tab opens in the conversation view, with its own result', async () => {
          // Settling on the conversation view is itself evidence the body
          // re-rendered: the tab being left behind is in the RAW view, so a body
          // that had not swapped yet would still be showing raw lines.
          await panel.selectRunTab(1, () => panel.expectMessagesMode(runColumn));
          // Both halves. The mode is the per-run scoping claim; the text is what
          // stops a panel that re-rendered the OTHER run's conversation from
          // satisfying it — the second silent way this component can be wrong,
          // and the one a reviewer would never spot, because the panel looks
          // entirely normal doing it.
          expect(
            await panel.messageText(runColumn, 'Assistant'),
            "the second tab's own result, not the first tab's",
          ).toBe(otherResult());
        });

        await test.step('Switching back finds the first tab still in raw mode', async () => {
          await panel.selectRunTab(0, () => panel.expectRawMode(runColumn));
          const lines = (await panel.readRawLines(runColumn)).join('\n');
          expect(lines, "the raw view belongs to the first tab's own run").toContain(
            firstTabResult,
          );
          expect(
            lines,
            "the first tab's raw view must not carry the other run's result",
          ).not.toContain(otherResult());
        });
      },
    );

    test(
      'copying in the conversation view yields the task result without the wrapper',
      { tag: ['@cap:experiments.suite-item-sidebar'] },
      async ({ suiteSidebarConversation, project, page, context }) => {
        const seed = suiteSidebarConversation;
        const panel = new SuiteExperimentPanelPage(page, project.id, seed.singleRun.datasetId, [
          seed.singleRun.experimentId,
        ]);
        const runColumn = { experimentName: seed.singleRun.experimentName };

        await test.step('Arm the clipboard and the toast recorder', async () => {
          // `CopyButton` goes through the `clipboard-copy` package, which writes
          // to the real system clipboard, so the read back needs the permission.
          await context.grantPermissions(['clipboard-read', 'clipboard-write']);
          // Before the first navigation: the recorder is an init script, and the
          // toast is dismissed on Radix's own timer, so a point-in-time locator
          // could not tell "never raised" from "raised and already gone".
          await startRecordingToasts(page);
        });

        await test.step('Open the conversation item', async () => {
          await panel.gotoItemRow(seed.conversation.datasetItemId);
          // Stated before copying, because what the control copies depends on
          // which view is on screen: the raw view's own control yields the whole
          // wrapper, by design.
          await panel.expectMessagesMode(runColumn);
        });

        await test.step('Copy, and the clipboard holds the task result alone', async () => {
          await panel.copyOutput(runColumn);
          const copied = await panel.readClipboardJson();

          // The whole result, compared as one object: a sibling key dropped from
          // the copy is as wrong as the wrapper leaking in, and both produce a
          // payload that parses perfectly.
          expect(copied, 'the clipboard after copying in the conversation view').toEqual({
            output: SUITE_TASK_RESULT,
            ...SUITE_OUTPUT_SIBLINGS,
          });
          // Stated outright as well, because it is the half the equality above
          // proves only incidentally — and it is the regression this assertion
          // exists for.
          expect(
            Object.keys(copied as Record<string, unknown>),
            "the copied payload must not carry the SDK wrapper's `input`",
          ).not.toContain('input');
        });

        await test.step('The copy was confirmed to the user', async () => {
          const toasts = await readRecordedToasts(page);
          expect(
            toasts.join('\n'),
            'the toasts raised since the page loaded — the copy must confirm itself, so a ' +
              'control that silently wrote nothing is not mistaken for one that worked',
          ).toContain('Successfully copied output');
        });
      },
    );
  },
);
