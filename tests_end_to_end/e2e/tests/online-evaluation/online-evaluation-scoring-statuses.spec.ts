import { test, expect } from '@e2e/fixtures';
import type { OnlineScoringStatusRef } from '@e2e/core/backend';
import { uuid7 } from '@e2e/core/backend';
import { buildConstantScoreMetric } from '@e2e/core/metrics';

/**
 * Why each rule has NOT scored an experiment trace — the new
 * `GET /v1/private/automations/evaluators/traces/{trace_id}/scoring-statuses`
 * (opik#9386, OPIK-9088).
 *
 * Before this release a Playground metric chip spun for as long as its score was
 * missing, which for a failed judge is forever. The backend now records, per
 * experiment trace and rule, whether scoring is `retrying`, `failed` or
 * `skipped` and why, and the chip renders that instead of spinning. Nothing in
 * `tests/online-evaluation/` asserts on the endpoint at all.
 *
 * Both tests are deterministic and free: no provider key, no LLM call, no
 * wall-clock dependence, and one REST-seeded trace each.
 *
 * ## Two tests, because the two things that can break are different
 *
 *   - **The statuses themselves**: one entry per rule that could not score, each
 *     carrying the reason, and NO entry for the rule that did. The second half
 *     is the one a per-rule lookup would miss — `clear()` removes a rule's
 *     status the moment it stores its scores, so "no entry" has to mean "scored"
 *     rather than "never ran".
 *   - **The `source=experiment` gate**: production traffic is deliberately not
 *     watched, because a status is one Redis key per trace per rule. That guard
 *     is invisible until it breaks — nothing fails, the install just grows a key
 *     per production trace — and it only means anything asserted as a PAIR, so
 *     the second test seeds two traces differing in nothing but `source`.
 *
 * ## What is NOT asserted here, and why
 *
 * `retrying` with its `attempt` / `max_attempts` bounds is only observable
 * through a test suite's assertion judge (`suite_assertion: true`), and the
 * exploration measured the `retrying` → `failed` transition at ~21.5 minutes of
 * reclaim clock — out of budget for a spec — with a `reason` decided by whatever
 * provider keys the workspace happens to hold. `skipped`/`no_score` looks
 * unreachable for a python rule at all: the evaluator answers 400 ("didn't
 * return any usable ScoreResult") whenever no score survives, so
 * `recordSkipped(NO_SCORE)` — which runs only on a 200 whose stored scores are
 * empty — is never reached, and both shapes that should land there come back
 * `failed`/`other`.
 *
 * The CHIP that renders all of this is also out of reach, and that is a property
 * of the deployment rather than an omission: `PlaygroundOutputCell` renders
 * `PlaygroundOutputError` in its place whenever the row errored, and on a
 * deployment with no working provider key every row of every run errors — the
 * backend, not the browser, makes the model call on a dataset run, so it cannot
 * be stubbed at the page either.
 */

/** How long the statuses may take to appear. The exploration saw them inside 5s. */
const STATUS_TIMEOUT_MS = 180_000;

/**
 * How long a production trace's empty list must STAY empty to count as "never
 * watched" rather than "not watched yet".
 *
 * A fixed wait, like `online-evaluation-unresolved-arguments-warn.spec.ts` and
 * `online-evaluation-thread-scope-batch-close.spec.ts`: the claim is that
 * nothing ever arrives, so there is no state to wait *for*. It starts only after
 * the experiment trace beside it has settled, which is what makes it a wait
 * about the gate and not about scoring being slow.
 */
const QUIET_PERIOD_MS = 30_000;

/** `state/reason`, the pair a reader of a chip tooltip is shown. */
const outcome = (status: OnlineScoringStatusRef): string => `${status.state}/${status.reason}`;

test.describe(
  'Online Evaluation — why a rule has not scored an experiment trace',
  { tag: ['@t2-cuj', '@area:online-evaluation'] },
  () => {
    test.setTimeout(420_000);

    test(
      'each rule reports why it has no score, and the rule that scored reports nothing',
      { tag: ['@cap:online-evaluation.rule-scoring-statuses'] },
      async ({ project, backendClient, testNamespace, automationRulesCleanup }) => {
        const unresolvedRuleName = `${testNamespace}-unres`;
        const judgeRuleName = `${testNamespace}-judge`;
        const controlRuleName = `${testNamespace}-control`;

        const rules = await test.step(
          'Create three experiment-scope rules, each engineered to land in a different outcome',
          async () => ({
            // Two declared arguments, neither of which the trace below can bind:
            // `metadata.ctx` and `output.execution_plan` are sub-paths under
            // sections it does not carry, which is what
            // `OnlineScoringEngine.toReplacements` drops. The engine refuses to
            // call the evaluator with an empty argument map, so this is the
            // `skipped`/`unresolved_arguments` arm.
            unresolved: await backendClient.createAutomationRule({
              projectId: project.id,
              name: unresolvedRuleName,
              samplingRate: 1,
              triggerScope: 'experiment',
              metric: buildConstantScoreMetric(unresolvedRuleName, ['ctx', 'plan']),
              arguments: { ctx: 'metadata.ctx', plan: 'output.execution_plan' },
            }),
            // A judge on a NAMESPACED custom provider the workspace holds no key
            // for, rather than on a built-in model such as `gpt-4o`. That choice
            // is what makes the reason deterministic: a built-in model's provider
            // is one key per workspace, so whether a judge reports
            // `not_configured`, `authentication` or `refused` would be decided by
            // what the workspace happens to hold — including a placeholder key a
            // sibling spec left behind. No provider of this name can exist, so
            // `LlmProviderKeyNotConfiguredException` — the exception this PR
            // introduced — is the only possible outcome. Nothing is seeded for it
            // and nothing needs cleaning up.
            judge: await backendClient.createLlmJudgeRule({
              projectId: project.id,
              name: judgeRuleName,
              model: `custom-llm/${testNamespace}-nokey/judge-model`,
              messages: [{ role: 'USER', content: 'Rate this output out of 10: {{output}}' }],
              samplingRate: 1,
              triggerScope: 'experiment',
            }),
            // The control. Its ABSENCE from the statuses list is the load-bearing
            // half of this test: a rule that stored every score it was due has
            // nothing left to explain, so its status is cleared. Without it, a
            // build that had stopped writing statuses for a rule that SUCCEEDED
            // would be indistinguishable from one that never offered it the
            // trace.
            control: await backendClient.createAutomationRule({
              projectId: project.id,
              name: controlRuleName,
              samplingRate: 1,
              triggerScope: 'experiment',
              metric: buildConstantScoreMetric(controlRuleName),
              arguments: { output: 'output.output' },
            }),
          }),
        );

        /** Rule id → the label this spec reports it under, so failures name a rule. */
        const labelOf = new Map<string, string>([
          [rules.unresolved, 'unresolved'],
          [rules.judge, 'judge'],
          [rules.control, 'control'],
        ]);

        await test.step('All three rules really are experiment-scope, enabled and sampling everything', async () => {
          // The statuses list is read by EXHAUSTION below, so the set of rules
          // that could write into it has to be pinned first. A fourth rule left
          // on the project by anything else would make the comparison fail for a
          // reason that has nothing to do with this endpoint.
          const onProject = await backendClient.listAutomationRulesForProject(project.id);
          expect(
            onProject.map((rule) => rule.name).sort(),
            'exactly these three rules may write a status for the seeded trace',
          ).toEqual([controlRuleName, judgeRuleName, unresolvedRuleName].sort());

          for (const [ruleId, label] of labelOf) {
            const rule = await backendClient.getAutomationRule(ruleId);
            // `trigger_scope` is the whole premise: a `production` rule is never
            // offered an experiment trace, so a silently wrong scope would spend
            // the test proving a property of a list nothing ever wrote to.
            expect(rule.triggerScope, `the ${label} rule must fire on experiment traces`).toBe(
              'experiment',
            );
            expect(rule.enabled, `a disabled ${label} rule scores nothing at all`).toBe(true);
            expect(
              rule.samplingRate,
              `every trace must be eligible for the ${label} rule`,
            ).toBe(1);
          }
        });

        const traceId = uuid7();
        await test.step('Seed one experiment-source trace for all three rules', async () => {
          // Rules first, trace second, and not interchangeably:
          // OnlineScoringSampler binds the project's rules at trace-creation
          // time, so a trace written before its rules is never offered to them.
          //
          // `endTime` is required for the trace to be scored at all —
          // `onTracesCreated` drops a trace with a null end time as a partial
          // write — and `output.output` is what the control rule binds, so the
          // control can succeed while the unresolved rule's two paths cannot.
          const now = new Date();
          await backendClient.createTraceWithSource({
            id: traceId,
            projectName: project.name,
            name: `${testNamespace}-experiment-trace`,
            source: 'experiment',
            input: { q: 'capital of France' },
            output: { output: 'Paris' },
            startTime: now,
            endTime: now,
          });
        });

        let statuses: OnlineScoringStatusRef[] = [];
        await test.step('The statuses settle on one entry per rule that could not score', async () => {
          // Polled on the WHOLE expected list rather than on a count, so a
          // transient `retrying` on the way to `failed` cannot be read as the
          // final answer, and the failure message carries the last list seen.
          await expect
            .poll(
              async () => {
                statuses = await backendClient.getTraceScoringStatuses(traceId);
                return statuses
                  .map((status) => `${labelOf.get(status.ruleId) ?? status.ruleId}:${outcome(status)}`)
                  .sort();
              },
              {
                message:
                  `scoring statuses for experiment trace ${traceId} — one entry per rule that ` +
                  'could not score it',
                timeout: STATUS_TIMEOUT_MS,
                intervals: [2_000, 5_000],
              },
            )
            // By exhaustion: exactly two entries and nothing else. A count of
            // matching entries would say nothing about a third entry beside
            // them — least of all one for the control rule, which is the
            // regression that would make every chip in the product read
            // "no score" over a score that was stored.
            .toEqual(
              [
                'judge:failed/not_configured',
                'unresolved:skipped/unresolved_arguments',
              ].sort(),
            );
        });

        await test.step('The rule that scored has no entry at all', async () => {
          // Implied by the comparison above, asserted separately for the message:
          // this is the claim `clear()` exists to satisfy, and the one a reader
          // of a failure here needs named.
          expect(
            statuses.map((status) => status.ruleId),
            `the control rule ${rules.control} stored its score, so it has nothing to explain`,
          ).not.toContain(rules.control);
        });

        await test.step('Neither entry claims to be a suite assertion or to be retrying', async () => {
          // `attempt` and `max_attempts` are documented as 0 when not retrying,
          // and `suite_assertion` distinguishes a suite's own judge from a
          // project rule. Both entries here are project rules in a terminal
          // state, so all three fields are pinned: a build that populated an
          // attempt count on a settled status would render "Retrying (attempt 1
          // of 0)" in the chip tooltip.
          for (const status of statuses) {
            const label = labelOf.get(status.ruleId) ?? status.ruleId;
            expect(status.suiteAssertion, `the ${label} rule is a project rule, not a suite's judge`).toBe(
              false,
            );
            expect(status.attempt, `a settled ${label} status carries no attempt`).toBe(0);
            expect(status.maxAttempts, `a settled ${label} status carries no attempt bound`).toBe(0);
          }
        });

        await test.step('The trace carries exactly the control rule\'s score', async () => {
          // What makes "no entry" mean "scored": settled rather than read once,
          // because the sampler enqueues the three rules onto their streams
          // independently.
          const settled = await backendClient.waitForTraceScoresSettled(traceId, {
            timeoutMs: STATUS_TIMEOUT_MS,
            quietPeriodMs: 15_000,
          });
          expect(
            settled.feedbackScores.map((score) => `${score.name}=${score.value}`).sort(),
            'exactly one score, from the one rule whose status was cleared',
          ).toEqual([`${controlRuleName}=1`]);
        });
      },
    );

    test(
      'a production trace is scored but never watched for scoring statuses',
      { tag: ['@cap:online-evaluation.rule-scoring-statuses'] },
      async ({ project, backendClient, testNamespace, automationRulesCleanup }) => {
        const unresolvedRuleName = `${testNamespace}-unres`;
        const controlRuleName = `${testNamespace}-control`;

        const rules = await test.step(
          'Create two rules that fire on BOTH production and experiment traces',
          async () => ({
            // `both`, not `experiment`: the point is that the two traces below
            // are offered to the SAME rules, so the only difference between them
            // is `source`. Under `experiment` the production trace would never be
            // sampled at all, and its empty statuses list would prove nothing.
            unresolved: await backendClient.createAutomationRule({
              projectId: project.id,
              name: unresolvedRuleName,
              samplingRate: 1,
              triggerScope: 'both',
              metric: buildConstantScoreMetric(unresolvedRuleName, ['ctx', 'plan']),
              arguments: { ctx: 'metadata.ctx', plan: 'output.execution_plan' },
            }),
            control: await backendClient.createAutomationRule({
              projectId: project.id,
              name: controlRuleName,
              samplingRate: 1,
              triggerScope: 'both',
              metric: buildConstantScoreMetric(controlRuleName),
              arguments: { output: 'output.output' },
            }),
          }),
        );

        await test.step('Both rules really are both-scope, enabled and sampling everything', async () => {
          const onProject = await backendClient.listAutomationRulesForProject(project.id);
          expect(
            onProject.map((rule) => rule.name).sort(),
            'exactly these two rules may write a status for either trace',
          ).toEqual([controlRuleName, unresolvedRuleName].sort());

          for (const [label, ruleId] of Object.entries(rules)) {
            const rule = await backendClient.getAutomationRule(ruleId);
            expect(
              rule.triggerScope,
              `the ${label} rule must be offered BOTH traces, or the pair proves nothing`,
            ).toBe('both');
            expect(rule.enabled, `a disabled ${label} rule scores nothing at all`).toBe(true);
            expect(rule.samplingRate, `every trace must be eligible for the ${label} rule`).toBe(1);
          }
        });

        const experimentTraceId = uuid7();
        const productionTraceId = uuid7();
        await test.step('Seed two traces with identical bodies, differing only in source', async () => {
          // Identical name, input, output and times. Anything else that differed
          // would be another explanation for one list being empty.
          const now = new Date();
          const body = {
            projectName: project.name,
            input: { q: 'capital of France' },
            output: { output: 'Paris' },
            startTime: now,
            endTime: now,
          } as const;
          await backendClient.createTraceWithSource({
            ...body,
            id: experimentTraceId,
            name: `${testNamespace}-trace`,
            source: 'experiment',
          });
          await backendClient.createTraceWithSource({
            ...body,
            id: productionTraceId,
            name: `${testNamespace}-trace`,
            source: 'sdk',
          });
        });

        await test.step('The experiment trace IS watched: its unresolvable rule reports a reason', async () => {
          // The positive control, and it has to come first: asserting only that
          // the production trace's list is empty would pass just as well against
          // a backend that had stopped writing statuses altogether.
          await expect
            .poll(
              async () => {
                const statuses = await backendClient.getTraceScoringStatuses(experimentTraceId);
                return statuses.map((status) => `${status.ruleId}:${outcome(status)}`).sort();
              },
              {
                message: `scoring statuses for experiment trace ${experimentTraceId}`,
                timeout: STATUS_TIMEOUT_MS,
                intervals: [2_000, 5_000],
              },
            )
            .toEqual([`${rules.unresolved}:skipped/unresolved_arguments`]);
        });

        await test.step('The production trace beside it reports nothing, and keeps reporting nothing', async () => {
          expect(
            await backendClient.getTraceScoringStatuses(productionTraceId),
            `production trace ${productionTraceId} shares the project and the rules with the ` +
              'experiment trace, and must not be watched',
          ).toEqual([]);

          // Again after the quiet period: the write is asynchronous, so a list
          // read the instant the experiment trace's entry appeared could be empty
          // simply because this trace's own status had not landed yet.
          await new Promise((resolve) => setTimeout(resolve, QUIET_PERIOD_MS));
          expect(
            await backendClient.getTraceScoringStatuses(productionTraceId),
            `nothing arrived for ${productionTraceId} in the ${QUIET_PERIOD_MS}ms after the ` +
              'experiment trace had settled either',
          ).toEqual([]);
        });

        await test.step('Both traces were nonetheless scored by the control rule', async () => {
          // The half that makes "empty" mean "not watched" rather than "not
          // scored". A production trace whose scoring had silently stopped would
          // also answer an empty statuses list, and that is a far worse bug than
          // the one this test is about.
          for (const [label, traceId] of [
            ['experiment', experimentTraceId],
            ['production', productionTraceId],
          ] as const) {
            const settled = await backendClient.waitForTraceScoresSettled(traceId, {
              timeoutMs: STATUS_TIMEOUT_MS,
              quietPeriodMs: 15_000,
            });
            expect(
              settled.feedbackScores.map((score) => `${score.name}=${score.value}`).sort(),
              `the ${label} trace was scored by the control rule and by nothing else`,
            ).toEqual([`${controlRuleName}=1`]);
          }
        });
      },
    );
  },
);
