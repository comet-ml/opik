import { test, expect } from '@e2e/fixtures';
import { OnlineEvaluationPage } from '@e2e/pom/online-evaluation.page';
import {
  openRouterRegion,
  type OpenRouterRegionInfo,
  type OpenRouterRegionName,
} from '@e2e/core/provider-keys';

/** The two models `DECISION_MODELS` declares, as the editor labels them. */
const JEV_MODELS = ['~typesafe/jev-latest', 'typesafe/jev-1.13'] as const;

/** The model this spec drives the refusal against — pinned, so the 400 names it. */
const JEV_PINNED = 'typesafe/jev-1.13';

/**
 * The chat model the Decisions API also serves, offered by the same picker.
 *
 * Read only as a label, never selected and never seeded into a rule:
 * `llm-model-policy` forbids the `gpt-6` fragment outright, and the claim this
 * option supports here needs nothing more than its presence — it is the control
 * that separates "the region check disabled the Jev options" from "the picker
 * failed to load and everything looks wrong".
 */
const LUNA_LABEL = 'GPT 6 Luna';

/**
 * The short names `REGIONAL_OPENROUTER_REGIONS` gives the two regions a refusal
 * can name. `global` and `unknown` are absent on purpose: neither is refusable
 * — `findUnservedRegion` filters on `isRegional()` — so the endpoint must never
 * report one as an unserved region, and this map is what makes that a failure
 * rather than an `undefined` spliced into an expected string.
 */
const REGIONAL_SHORT_NAMES: Partial<Record<OpenRouterRegionName, string>> = {
  eu: 'EU',
  us: 'US',
};

const QUESTION = 'Does the output fully answer the input?';
const SCORE_NAME = 'Task completion';

/**
 * The region this deployment will not serve `model` in, and its short name — or
 * `null` when the deployment serves it.
 *
 * The short name is asserted rather than defaulted: an unserved region outside
 * `REGIONAL_OPENROUTER_REGIONS` would otherwise splice `undefined` into every
 * expected string below and fail as a text mismatch, which reads like a reworded
 * message rather than what it is — an endpoint reporting a region that cannot
 * refuse anything.
 */
function unservedRegion(
  info: OpenRouterRegionInfo,
  model: string,
): { region: OpenRouterRegionName; short: string } | null {
  const unavailable = info.unavailableDecisionModels.find((entry) => entry.model === model);
  if (!unavailable) return null;
  const short = REGIONAL_SHORT_NAMES[unavailable.region];
  expect(
    short,
    `the endpoint reported '${model}' unserved in region '${unavailable.region}', which is not ` +
      'a regional OpenRouter — only eu and us can refuse a decision model',
  ).toBeTruthy();
  return { region: unavailable.region, short: short as string };
}

/**
 * The reason the editor must show against a decision model the deployment will
 * not run — `getDecisionModelUnavailableReason`'s two wordings — or `null` when
 * this deployment serves the model.
 *
 * Which wording applies is not cosmetic, and it is the last commit of #9857:
 * the server checks its own decisions URL BEFORE the workspace's region, so an
 * unserved region that differs from the workspace's can only have come from the
 * decisions endpoint. A workspace on Global whose server decides in the EU was
 * being told "Not available in OpenRouter's EU region" while the provider
 * dialog said "Region: Global" — two true-looking statements that contradict
 * each other, and an administrator reading them would go looking for a
 * workspace setting that cannot fix it.
 */
function expectedUnavailableReason(info: OpenRouterRegionInfo, model: string): string | null {
  const unserved = unservedRegion(info, model);
  if (unserved === null) return null;
  return unserved.region === info.region
    ? `Not available in OpenRouter's ${unserved.short} region`
    : `Not available: this server's OpenRouter Decisions endpoint is in the ${unserved.short} region`;
}

/**
 * The 400 the backend answers for the same state —
 * `ProviderRequestRefusedException.Reason.JEV_NOT_IN_OPEN_ROUTER_{EU,US}`,
 * quoted in full because a refusal a user cannot act on is the failure mode: it
 * has to name the model family, the region, and what to do instead.
 *
 * Unlike the editor's reason, this wording does NOT change with whose region is
 * at fault: the backend names the region that refuses the model and nothing
 * about where that region came from.
 */
function expectedRefusalMessage(info: OpenRouterRegionInfo, model: string): string | null {
  const unserved = unservedRegion(info, model);
  if (unserved === null) return null;
  return (
    `TypeSafe Jev is not available in OpenRouter's ${unserved.short} region ` +
    '(OpenRouter serves it only on openrouter.ai), so this rule needs another model'
  );
}

/**
 * TypeSafe Jev is offered, and saved, only where OpenRouter serves it
 * (opik#9857, OPIK-9028).
 *
 * OpenRouter lists endpoints for Jev on `openrouter.ai` alone — not on
 * `eu.openrouter.ai` or `us.openrouter.ai` — so a deployment whose decisions
 * URL or whose workspace key sits in a regional OpenRouter cannot score with
 * it at all. #9857 makes that visible in two places at once: the rule editor
 * greys the model out with the reason, and `DecisionModelRuleValidator` refuses
 * an ENABLED rule on it with a 400 before anything is stored.
 *
 * Both failure directions are silent, which is why this is worth a permanent
 * spec. An over-eager refusal blocks a legitimate rule on a deployment that
 * CAN serve Jev, and leaves no trace beyond a greyed-out option. An under-eager
 * one lets a user build and enable a rule that can only ever fail at scoring
 * time, one trace at a time, in a log nobody reads.
 *
 * ## What each deployment proves
 *
 * Every expectation is derived from
 * `GET /v1/private/llm-provider-key/openrouter/region`'s
 * `unavailable_decision_models`, never from a hard-coded region, because the
 * answer is deployment configuration (`openRouterUrl`,
 * `openRouterDecisionsUrl`) as much as workspace state:
 *
 *   - Where the list is EMPTY (a default install, Global), the spec is the
 *     over-eager-refusal control: both Jev options must be offered enabled and
 *     with no reason attached, and an enabled Jev rule must save 201.
 *   - Where it is NOT empty (a regional deployment), the spec pins the refusal:
 *     each listed model disabled with its own wording, and 400 with the
 *     TypeSafe text on create and on update.
 *
 * Deliberately READ-ONLY on the OpenRouter provider key. The region follows
 * that single workspace-wide row, so forcing a region by moving its `base_url`
 * would refuse the enabled Jev rule
 * `online-evaluation-jev-decision-model.spec.ts` creates in parallel. The
 * regional half of this spec was proven by moving it on an isolated local
 * build; nothing here does.
 *
 * Free and deterministic: no rule created here is ever scored — the project
 * holds no traces — and the refusal happens before any request leaves Opik, so
 * no provider is called on either branch. The capability tag follows the
 * estate's existing precedent of folding decision-model rules under
 * `create-llm-judge-rule` (see the taxonomy's own note on that key, and
 * `online-evaluation-jev-decision-model.spec.ts`).
 */
test.describe(
  'Online Evaluation — Jev availability by OpenRouter region',
  { tag: ['@t2-cuj', '@area:online-evaluation'] },
  () => {
    test(
      'the decision-model picker disables exactly the Jev models the region does not serve',
      { tag: ['@cap:online-evaluation.create-llm-judge-rule'] },
      async ({ project, openRouterProvider, page }) => {
        const rules = new OnlineEvaluationPage(page);

        const info = await test.step('Read the region the server reports', async () => {
          expect(
            openRouterProvider.configured,
            'a Jev model resolves only through OpenRouter',
          ).toBe(true);
          return openRouterRegion();
        });

        await test.step('Open a blank decision-model rule and its model select', async () => {
          await rules.goto(project.id);
          await rules.waitForReady();
          await rules.openCreateRulePanel('Decision model', 'Task completion');
          await rules.openDecisionModelSelect();
        });

        await test.step(`"${LUNA_LABEL}" is offered and never disabled`, async () => {
          // The control, asserted FIRST: a picker that failed to load renders
          // no options at all, and every Jev assertion below would then pass or
          // fail for the wrong reason. Luna is an OpenAI model reached through
          // its own Decisions API, so no OpenRouter region can refuse it.
          const luna = rules.decisionModelOption(LUNA_LABEL);
          await expect(luna, 'the model select rendered its options').toHaveCount(1);
          await expect(luna, 'no OpenRouter region can refuse an OpenAI model').not.toHaveAttribute(
            'aria-disabled',
            'true',
          );
          await expect(luna, 'and it carries no unavailability reason').toHaveText(LUNA_LABEL);
        });

        for (const model of JEV_MODELS) {
          const reason = expectedUnavailableReason(info, model);
          await test.step(
            reason === null
              ? `"${model}" is offered enabled in region '${info.region}'`
              : `"${model}" is disabled with its reason in region '${info.region}'`,
            async () => {
              const option = rules.decisionModelOption(model);
              // Exactly one, not `.first()`: an ambiguous match would mean the
              // assertions below are about whichever option happened to render
              // first.
              await expect(option, `the select offers "${model}" exactly once`).toHaveCount(1);

              if (reason === null) {
                await expect(
                  option,
                  `this deployment serves "${model}", so it must be selectable`,
                ).not.toHaveAttribute('aria-disabled', 'true');
                // The whole text, not just the absence of one string: a
                // `SelectItem` with a `description` renders it inside the
                // option, so an option whose text is exactly its label is an
                // option with no reason attached at all.
                await expect(
                  option,
                  `an available model carries no unavailability reason`,
                ).toHaveText(model);
                return;
              }

              await expect(
                option,
                `this deployment does not serve "${model}", so it must not be selectable`,
              ).toHaveAttribute('aria-disabled', 'true');
              await expect(
                rules.decisionModelOptionReason(model, reason),
                'the reason names the region that refuses it, in the wording its source implies',
              ).toHaveCount(1);
            },
          );
        }

        await test.step('Leave the editor without saving', async () => {
          // Two presses, each with its own assertion, because the select and
          // the editor are two dismissable layers and Escape is observed to
          // take both at once: the first press always leaves the listbox
          // closed, the second closes the editor if it is still open and hits
          // nothing if it is not. Dismissing rather than clicking Cancel for
          // the same reason — the open listbox owns the pointer, so a Cancel
          // click lands on its overlay.
          await page.keyboard.press('Escape');
          await expect(page.getByRole('listbox'), 'the model select closed').toHaveCount(0);
          await page.keyboard.press('Escape');
          await rules.waitForPanelClosed();
          await expect(
            rules.ruleRows,
            'the editor was dismissed without creating a rule',
          ).toHaveCount(0);
        });
      },
    );

    test(
      'an enabled Jev rule is refused where the region does not serve it, a disabled one is not',
      { tag: ['@cap:online-evaluation.create-llm-judge-rule'] },
      async ({
        project,
        backendClient,
        openRouterProvider,
        testNamespace,
        automationRulesCleanup,
      }) => {
        // No browser at all, which is the right surface rather than a
        // shortcut: the rule this arm is about lives in
        // `DecisionModelRuleValidator`, the editor has no control that can send
        // an update with only `enabled` changed, and driving a UI to watch a
        // 400 arrive would assert the panel's toast instead of the validator.
        //
        // `automationRulesCleanup` is named and never called: requesting it IS
        // the whole API. It discovers the project's rules at teardown, which is
        // needed because rules do not cascade with their project.
        const info = await test.step('Read the region the server reports', async () => {
          expect(
            openRouterProvider.configured,
            'a Jev model resolves only through OpenRouter',
          ).toBe(true);
          return openRouterRegion();
        });
        const refusal = expectedRefusalMessage(info, JEV_PINNED);

        const enabledName = `${testNamespace}-jev-enabled`;
        const disabledName = `${testNamespace}-jev-disabled`;
        const controlName = `${testNamespace}-chat-judge-control`;

        await test.step(`Creating an ENABLED rule on "${JEV_PINNED}"`, async () => {
          const created = await backendClient.createDecisionModelRuleRaw({
            projectId: project.id,
            name: enabledName,
            model: JEV_PINNED,
            question: QUESTION,
            scoreName: SCORE_NAME,
            enabled: true,
          });
          if (refusal === null) {
            expect(
              created.status,
              `this deployment serves ${JEV_PINNED}, so the rule must save: ${created.message}`,
            ).toBe(201);
            return;
          }
          expect(created.status, `the refusal answered ${created.status}`).toBe(400);
          expect(created.message, 'the refusal names the model family, the region and the way out')
            .toBe(refusal);
          expect(
            created.location,
            'a refused create must not report a created resource',
          ).toBeNull();
        });

        const disabledId = await test.step('A DISABLED rule on the same model always saves', async () => {
          // The validator checks enabled rules only, on both branches: a rule
          // that cannot score yet is a legitimate draft, and refusing it would
          // make the model unselectable rather than unusable.
          const created = await backendClient.createDecisionModelRuleRaw({
            projectId: project.id,
            name: disabledName,
            model: JEV_PINNED,
            question: QUESTION,
            scoreName: SCORE_NAME,
            enabled: false,
          });
          expect(
            created.status,
            `a disabled Jev rule must save on every deployment: ${created.message}`,
          ).toBe(201);
          const id = created.location?.split('/').filter(Boolean).pop() ?? '';
          expect(id, `the 201 carried a usable Location header (got '${created.location}')`).not.toBe(
            '',
          );
          return id;
        });

        await test.step('Enabling that rule is judged the same way as creating one', async () => {
          // The half an create-only guard would miss: a rule enabled after the
          // fact reaches the scorer by exactly the same path, so the validator
          // has to run on the UPDATE too.
          const patched = await backendClient.setAutomationRuleEnabledRaw(
            disabledId,
            project.id,
            true,
          );
          if (refusal === null) {
            expect(
              patched.status,
              `this deployment serves ${JEV_PINNED}, so enabling must save: ${patched.message}`,
            ).toBe(204);
            expect(
              (await backendClient.getAutomationRule(disabledId)).enabled,
              'the rule is enabled after the save',
            ).toBe(true);
            return;
          }
          expect(patched.status, `the refused update answered ${patched.status}`).toBe(400);
          expect(patched.message, 'the update is refused in the same words as the create').toBe(
            refusal,
          );
          expect(
            (await backendClient.getAutomationRule(disabledId)).enabled,
            'the refused update did not partially apply — the rule is still disabled',
          ).toBe(false);
        });

        await test.step('A chat LLM-as-a-Judge rule is unaffected', async () => {
          // The second over-eager-refusal control, and the one the UI arm
          // cannot make: the region check must be scoped to OpenRouter decision
          // models, not to enabled judge rules in general. Seeded on the
          // client's default `gpt-4o` and never called — the project holds no
          // traces.
          const id = await backendClient.createLlmJudgeRule({
            projectId: project.id,
            name: controlName,
            messages: [{ role: 'USER', content: `${QUESTION} {{output}}` }],
            enabled: true,
          });
          expect(id, 'an ordinary judge rule still saves in any region').not.toBe('');
        });

        await test.step('The project holds exactly the rules that were allowed to be created', async () => {
          // By exhaustion rather than by looking each one up: a refused create
          // that had stored the rule anyway is the defect this arm exists to
          // catch, and it is invisible to an assertion that only asks whether
          // the rules it expects are present.
          const listed = await backendClient.listAutomationRulesForProject(project.id);
          const expected = [disabledName, controlName, ...(refusal === null ? [enabledName] : [])];
          expect(listed.map((rule) => rule.name).sort(), 'every rule under the project').toEqual(
            expected.sort(),
          );
        });
      },
    );
  },
);
