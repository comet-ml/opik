import { test, expect } from '@e2e/fixtures';
import { uuid7 } from '@e2e/core/backend';
import { AnnotationQueuesPage } from '@e2e/pom/annotation-queue.page';

/**
 * The create / edit annotation-queue sheet's AUTOMATION section — the filter
 * blocks opik#9831 (OPIK-8842) put there in place of the score-condition rows.
 *
 * `annotation-queue-form-sheet.spec.ts` is the only spec that opens this sheet
 * at all, and it drives the name, the instructions, the annotator-view card and
 * the submit. It never touches the automation section, so the whole filter-block
 * UI — building a filter, storing it, reading it back — is unasserted, on a
 * build where that section is the queue's only way to fill itself.
 *
 * ## The three claims, and why they fail separately
 *
 * **One: the sheet can build a filter, and the queue stores exactly it.** The
 * blocks are a translation layer — `toAutomationFilters` runs the block values
 * through the Logs page's own `chipsToFilters`/`processFiltersArray` — so the
 * thing that can go wrong is the sheet sending a filter that is not the one the
 * user built. Read back over REST, because nothing on the queues list shows a
 * filter, which is exactly why a wrong one would be silent.
 *
 * **Two: an edit made while turning automation off is kept.** This is the
 * regression `413c491` fixed, and the reason it is worth a permanent test is the
 * failure mode: an absent `filter_groups` means "keep what is stored", so a
 * disable-save that omitted it silently REVERTED the user's filter edits. No
 * error, no toast, nothing on screen — the edit simply came back as the old
 * value on the next open. Scoped to one test so it names that bug if it returns.
 *
 * **Three: the groups the dialog cannot edit survive the same save.** Claim two
 * is implemented by sending the filter groups back, and the obvious way to get
 * that wrong is to send back only the groups the dialog renders — silently
 * dropping the extra groups only the API can create. The two claims pull in
 * opposite directions, so a fix for one that broke the other has to fail here.
 *
 * ## Deterministic
 *
 * Pure UI plus REST. Nothing here waits on routing, no trace is ever written,
 * and no provider key is needed. Every seeded queue is created over REST before
 * the browser opens and registered for teardown the moment its id exists —
 * queues cascade with neither the project fixture nor `global-teardown.ts`'s
 * run-prefix sweep.
 */

/** The filter block these specs build and edit, and the field it writes. */
const TAGS_FIELD = 'tags';

test.describe(
  'Annotation queues — the sheet’s automation filter blocks',
  { tag: ['@t2-cuj', '@area:annotation-queues'] },
  () => {
    test(
      'the create sheet builds a Tags filter, the queue stores exactly it, and reopening shows it back',
      { tag: ['@cap:annotation-queues.create-queue'] },
      async ({ project, backendClient, testNamespace, registerAnnotationQueueCleanup, page }) => {
        test.setTimeout(180_000);
        const queues = new AnnotationQueuesPage(page);
        const queueName = `${testNamespace}-ui-automation-queue`;
        const tagValue = `${testNamespace}-uitag`;

        const sheet = await test.step('Open Create queue and turn automation on', async () => {
          await queues.goto(project.id);
          await queues.waitForReady();
          const created = await queues.openCreateQueueDialog();
          await created.nameInput.fill(queueName);
          await created.setAutomationEnabled(true);
          return created;
        });

        await test.step('Build a Tags filter block set to contain the tag', async () => {
          await sheet.addFilterBlock(TAGS_FIELD);
          // The default operator for `tags` is `contains`, which is the one this
          // filter wants — asserted so the submit below is known to be sending
          // the operator the block displays, rather than whatever the block
          // happened to fall back to.
          await expect(
            sheet.filterBlockOperator(TAGS_FIELD),
            'a new Tags block opens on its default operator',
          ).toHaveText('Contains');
          await sheet.setFilterBlockValue(TAGS_FIELD, tagValue);
        });

        const queueId = await test.step('Submit "Create queue"', async () => {
          const id = await sheet.submitAndCaptureQueueId();
          // Registered the instant the id exists, before any assertion can
          // throw: a trailing cleanup step would be skipped by exactly the
          // failures that leave the workspace dirtiest.
          registerAnnotationQueueCleanup(id, queueName);
          return id;
        });

        await test.step('The queue stored that filter, and nothing else', async () => {
          const automation = await backendClient.getAnnotationQueueFilterAutomation(queueId);
          expect(
            automation,
            'a queue created with automation on must read back with an automation block',
          ).not.toBeNull();
          // The WHOLE block compared, not a lookup inside it. A sheet that sent
          // the user's filter alongside an empty group, a stray second filter,
          // or a ceiling nobody ticked would satisfy any assertion that only
          // went looking for the tag.
          expect(automation).toEqual({
            enabled: true,
            maxItemsInQueue: null,
            filterGroups: [[{ field: TAGS_FIELD, operator: 'contains', value: tagValue }]],
          });
        });

        await test.step('Reopening the sheet shows the stored filter back', async () => {
          await queues.waitForReady();
          await expect(
            queues.queueRow(queueId),
            'the new queue has a row of its own in the list',
          ).toHaveCount(1);

          const reopened = await queues.openEditQueueDialog(queueId);
          await expect(
            reopened.automationSwitch,
            'the sheet reopens with automation on, as it was saved',
          ).toBeChecked();
          await expect(
            reopened.filterBlock(TAGS_FIELD),
            'and with exactly one Tags block, rehydrated from the stored filter',
          ).toHaveCount(1);
          await expect(reopened.filterBlockOperator(TAGS_FIELD)).toHaveText('Contains');
          await expect(reopened.filterBlockValueInput(TAGS_FIELD)).toHaveValue(tagValue);
        });
      },
    );

    test(
      'a filter edited while automation is turned off in the same save is stored as edited',
      { tag: ['@cap:annotation-queues.edit-queue'] },
      async ({ project, backendClient, testNamespace, registerAnnotationQueueCleanup, page }) => {
        test.setTimeout(180_000);
        const queues = new AnnotationQueuesPage(page);
        const storedTag = `${testNamespace}-stored`;
        const editedTag = `${testNamespace}-edited`;

        const queueId = uuid7();
        const queueName = `${testNamespace}-disable-edit-queue`;
        const bystanderId = uuid7();
        const bystanderName = `${testNamespace}-bystander-queue`;
        const bystanderTag = `${testNamespace}-bystander`;
        const bystanderAutomation = {
          enabled: true,
          maxItemsInQueue: null,
          filterGroups: [[{ field: TAGS_FIELD, operator: 'contains', value: bystanderTag }]],
        };

        await test.step('Seed the queue to edit and a bystander nothing opens', async () => {
          for (const [id, name, tag] of [
            [queueId, queueName, storedTag],
            [bystanderId, bystanderName, bystanderTag],
          ] as const) {
            registerAnnotationQueueCleanup(id, name);
            const { status, message } = await backendClient.createAnnotationQueue({
              id,
              projectId: project.id,
              name,
              scope: 'trace',
              automation: {
                enabled: true,
                filterGroups: [[{ field: TAGS_FIELD, operator: 'contains', value: tag }]],
              },
            });
            expect(status, `creating ${name} answered: ${message}`).toBe(201);
          }
        });

        const sheet = await test.step('Open the edit sheet, which hydrates onto the stored filter', async () => {
          await queues.goto(project.id);
          await queues.waitForReady();
          const edit = await queues.openEditQueueDialog(queueId);
          // The premise of the whole test: an edit "replaced the stored value"
          // is only a claim if the sheet was showing the stored value to begin
          // with. A sheet that hydrated EMPTY would make the save below a
          // first write, which the bug this guards would also survive.
          await expect(edit.automationSwitch, 'automation hydrates on').toBeChecked();
          await expect(edit.filterBlock(TAGS_FIELD)).toHaveCount(1);
          await expect(edit.filterBlockValueInput(TAGS_FIELD)).toHaveValue(storedTag);
          return edit;
        });

        await test.step('Change the tag AND turn automation off, then save once', async () => {
          // Order matters, and not only for the bug: the automation section
          // unmounts its filter blocks the moment the switch goes off, so the
          // edit has to be made while they are still on screen. That is also
          // precisely the user action that used to lose the edit.
          await sheet.setFilterBlockValue(TAGS_FIELD, editedTag);
          await sheet.setAutomationEnabled(false);
          await expect(
            sheet.filterBlock(TAGS_FIELD),
            'turning automation off hides the blocks, so the save carries only what the form holds',
          ).toHaveCount(0);
          await sheet.saveChanges(queueId);
        });

        await test.step('The stored automation is off AND carries the edited tag', async () => {
          const automation = await backendClient.getAnnotationQueueFilterAutomation(queueId);
          expect(automation, 'the queue must still carry an automation block').not.toBeNull();
          // Both halves in one comparison. Asserting `enabled: false` alone
          // passes on the bug (the disable landed, the edit did not), and
          // asserting the tag alone passes on a save that forgot to disable.
          expect(automation).toEqual({
            enabled: false,
            maxItemsInQueue: null,
            filterGroups: [[{ field: TAGS_FIELD, operator: 'contains', value: editedTag }]],
          });
        });

        await test.step('…and reopening shows the edit, not the value it replaced', async () => {
          // The user-visible half, and the one the bug actually presented as:
          // the stored value could be right while the sheet showed the old one,
          // or the sheet could show the edit over a store that reverted it.
          await queues.waitForReady();
          const reopened = await queues.openEditQueueDialog(queueId);
          await expect(
            reopened.automationSwitch,
            'the sheet reopens with automation off, as it was saved',
          ).not.toBeChecked();
          await expect(
            reopened.filterBlock(TAGS_FIELD),
            'the blocks are hidden while automation is off',
          ).toHaveCount(0);

          // Turning it back on reveals the block the sheet hydrated from the
          // stored filter — the only way to read it, and a read of the same
          // hydration path a later editor would get.
          await reopened.setAutomationEnabled(true);
          await expect(reopened.filterBlock(TAGS_FIELD)).toHaveCount(1);
          await expect(reopened.filterBlockOperator(TAGS_FIELD)).toHaveText('Contains');
          await expect(reopened.filterBlockValueInput(TAGS_FIELD)).toHaveValue(editedTag);
          // Discarded rather than saved: this step is a read, and a save here
          // would turn the queue's automation back on behind the assertion
          // above.
          await reopened.cancel();
        });

        await test.step('The queue nothing opened still holds its own automation', async () => {
          // The bystander. A PATCH aimed at the wrong id, or one the backend
          // fanned out across the project's queues, would satisfy every
          // assertion above exactly as well as the correct save does.
          const bystander = await backendClient.getAnnotationQueueFilterAutomation(bystanderId);
          expect(bystander, 'the bystander must still carry its automation block').not.toBeNull();
          expect(bystander).toEqual(bystanderAutomation);
        });
      },
    );

    test(
      'turning automation off keeps the filter groups only the API can create',
      { tag: ['@cap:annotation-queues.edit-queue'] },
      async ({ project, backendClient, testNamespace, registerAnnotationQueueCleanup, page }) => {
        test.setTimeout(180_000);
        const queues = new AnnotationQueuesPage(page);
        const queueId = uuid7();
        const queueName = `${testNamespace}-two-group-queue`;
        // Two groups: the dialog edits the first as blocks and cannot represent
        // a second at all, so this is the shape where "send the groups back"
        // and "send back only what I render" give different answers.
        const filterGroups = [
          [{ field: TAGS_FIELD, operator: 'contains', value: `${testNamespace}-group-one` }],
          [
            {
              field: 'feedback_scores',
              operator: '>',
              key: `${testNamespace}-relevance`,
              value: '0.8',
            },
          ],
        ];

        await test.step('Seed a queue whose automation carries two filter groups', async () => {
          registerAnnotationQueueCleanup(queueId, queueName);
          const { status, message } = await backendClient.createAnnotationQueue({
            id: queueId,
            projectId: project.id,
            name: queueName,
            scope: 'trace',
            automation: { enabled: true, filterGroups },
          });
          expect(status, `creating the two-group queue answered: ${message}`).toBe(201);

          const stored = await backendClient.getAnnotationQueueFilterAutomation(queueId);
          expect(stored, 'the seeded queue must read back with an automation block').not.toBeNull();
          // The premise: the queue really holds two groups. Without it, "both
          // groups survived" would be true of a queue that only ever had one.
          expect(stored).toEqual({ enabled: true, maxItemsInQueue: null, filterGroups });
        });

        const sheet = await test.step('Open the edit sheet, which says it is carrying a group it cannot edit', async () => {
          await queues.goto(project.id);
          await queues.waitForReady();
          const edit = await queues.openEditQueueDialog(queueId);
          await expect(edit.automationSwitch).toBeChecked();
          await expect(
            edit.filterBlock(TAGS_FIELD),
            'the first group is rendered as a block, so the save rebuilds it from the form',
          ).toHaveCount(1);
          // The discriminating half. A dialog that never loaded the second group
          // would leave it alone just as convincingly as one that carried it
          // back — until a save rebuilt `filter_groups` from the blocks and
          // dropped it. The note is the dialog saying it knows the group is
          // there.
          await expect(
            edit.apiFilterGroupsNote,
            'the sheet names the group it is keeping as it is',
          ).toHaveText(
            'Traces matching 1 other filter group set through the API are added too. ' +
              'They are kept as they are.',
          );
          return edit;
        });

        await test.step('Turn automation off, touching no filter, and save', async () => {
          await sheet.setAutomationEnabled(false);
          await sheet.saveChanges(queueId);
        });

        await test.step('Both groups are stored exactly as they were, with automation off', async () => {
          const automation = await backendClient.getAnnotationQueueFilterAutomation(queueId);
          expect(automation, 'the queue must still carry an automation block').not.toBeNull();
          // Compared whole, and in order: a save that kept both groups but
          // swapped them, or that rewrote the score filter's `>` into the `>=`
          // the chip used to coerce it to, changes what the automation matches
          // the moment it is turned back on.
          expect(automation).toEqual({ enabled: false, maxItemsInQueue: null, filterGroups });
        });
      },
    );
  },
);
