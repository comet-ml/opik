import { test, expect } from '@e2e/fixtures';

/**
 * A Gemini setting whose VALUE will not do is refused when a dataset run is
 * submitted, before any experiment is written (OPIK-9367, opik#9823).
 *
 * Two things here that no sibling spec reaches.
 *
 * **The endpoint.** `playground-gemini-custom-parameters-gate.spec.ts` drives
 * the blocking `POST /v1/private/chat/completions`, and
 * `playground-gemini-extra-body-run-error.spec.ts` the streaming one. Neither
 * touches `POST /v1/private/experiments/execute`, which is what the Playground
 * sends when a run has a DATASET under it — and that path reaches the same gate
 * through its own door, `ExperimentExecutionService.validatePrompts`, with
 * state to lose if the order is wrong. The refusal has to arrive before the
 * experiment row, or a user gets a 400 and an experiment they never ran.
 *
 * **The reason.** The gate spec covers an unrecognised KEY and a value outside
 * one provider's enum. The release's other half is `JsonUtils.readValueStrictly`
 * — the strict read that makes a value of the wrong SHAPE a refusal instead of
 * a dropped key. A lenient read is what shipping this wrong would restore, and
 * it fails in the expensive direction: Google answers a `GenerateContentConfig`
 * field it cannot use with a completion and no complaint, so `topK: 1.5` would
 * cost a billed run the setting never shaped, with nothing to debug from.
 *
 * API-level and no page opened. Every refusal below fires inside
 * `validatePrompts`, before any provider is contacted — so the assertions are
 * free, need no working Google credential, and cannot be made flaky by a
 * provider. `@cap:playground.model-parameter-gate` is that gate; the box that
 * feeds it is `configure-model-settings` and is covered by
 * `playground-gemini-extra-body-parameters.spec.ts`.
 *
 * ## Why the accepted control is a whole experiment
 *
 * Because "a bad value is refused and nothing is created" is equally satisfied
 * by a build that refuses every request carrying `custom_parameters` at all,
 * and by one where this endpoint creates no experiments for anyone. The control
 * sends a `topK` the record DOES take, and must be accepted and must leave an
 * experiment behind — which is what makes the empty experiment list after each
 * refusal a statement about the refusal rather than about the endpoint.
 */

/** `GeminiCustomParameters.toBadRequest`, for a value Jackson could not bind. */
const WRONG_TYPE = 'Gemini setting in custom_parameters has a value of the wrong type';
/** `GeminiCustomParameters.toBadRequest`, for an unrecognised property. */
const UNSUPPORTED_SETTING = 'Unsupported Gemini setting in custom_parameters';
/** `requirePositiveMaxOutputTokens`. */
const NOT_POSITIVE = 'Gemini setting in custom_parameters must be above 0';
/** `requireCompleteSafetySettings`. */
const INCOMPLETE_SAFETY = 'Gemini safety setting in custom_parameters needs a category and a threshold';

/** Gemini 2.5 Flash on Google AI Studio, as the request spells it. */
const MODEL = 'gemini-2.5-flash';

/** The prompt every submit carries — `{{input}}` is the dataset fixture's own column. */
const MESSAGES = [{ role: 'user', content: '{{input}}' }];

/**
 * The five payloads that must be refused, each standing for a different part of
 * the read.
 *
 * `top_k` is Jackson refusing an unknown property, and it is the misspelling
 * that matters in practice: it is `topK` written the way every other parameter
 * in an Opik request body is written, so it is the exact key a regression in
 * the frontend's `snakeCaseObj` would send.
 *
 * `topK: 1.5` and `logprobs: 2.5` are the strict read itself — whole-number
 * settings handed a fraction. The lenient alternative is not an error but a
 * TRUNCATION, which is the worst of the three outcomes: the run proceeds with
 * a value the user did not ask for. Two of them, on two different settings, so
 * a build that happened to coerce one record component still fails.
 *
 * `maxOutputTokens: 0` binds fine and is refused by a rule of its own: a cap of
 * zero could only ever produce an empty answer.
 *
 * The incomplete `safetySettings` entry is the nested case — a well-formed list
 * holding an object that is missing a required member, which is where a
 * validator that only checked the top level would stop looking. Its message
 * names the INDEX, which is the only thing that would let a user with several
 * entries find the one at fault.
 */
const REFUSED = [
  {
    label: 'a key written in snake_case',
    customParameters: { top_k: 40 },
    expect: UNSUPPORTED_SETTING,
    names: "key 'top_k'",
  },
  {
    label: 'a fractional topK, where a whole number is expected',
    customParameters: { topK: 1.5 },
    expect: WRONG_TYPE,
    names: "key 'topK'",
  },
  {
    label: 'a fractional logprobs',
    customParameters: { logprobs: 2.5 },
    expect: WRONG_TYPE,
    names: "key 'logprobs'",
  },
  {
    label: 'a maxOutputTokens of zero',
    customParameters: { maxOutputTokens: 0 },
    expect: NOT_POSITIVE,
    names: "key 'maxOutputTokens'",
  },
  {
    label: 'a safety setting with a category but no threshold',
    customParameters: {
      safetySettings: [{ category: 'HARM_CATEGORY_HARASSMENT' }],
    },
    expect: INCOMPLETE_SAFETY,
    names: "key 'safetySettings[0]'",
  },
] as const;

/** A setting the record takes, with a value of the right shape. */
const ACCEPTED = { topK: 40 } as const;

test.describe(
  'Playground — the Gemini custom_parameters gate on a dataset run',
  { tag: ['@t2-cuj', '@area:playground'] },
  () => {
    test(
      'each refused value is a 400 at submit with no experiment written, while a valid one is accepted',
      { tag: ['@cap:playground.model-parameter-gate'] },
      async ({
        modelRegistryProviders,
        dataset,
        project,
        backendClient,
        testNamespace,
        registerExperimentCleanup,
        registerProjectTracesCleanup,
      }) => {
        expect(
          modelRegistryProviders.providers,
          'the workspace needs a Gemini key before the gate is reachable at all — the key ' +
            'lookup runs first, and without one every payload alike answers "API key not configured"',
        ).toContain('gemini');

        // The accepted control below really runs, so it writes traces into the
        // project. `deleteProject` does not cascade to them and the
        // global-teardown sweep knows nothing about traces, so they are
        // registered rather than left behind.
        registerProjectTracesCleanup(project.id);

        await test.step('The dataset starts with no experiments — the baseline every assertion below is against', async () => {
          expect(
            await backendClient.listExperimentsForDataset(dataset.id),
            'a fixture-seeded dataset nothing else writes to',
          ).toEqual([]);
        });

        for (const refused of REFUSED) {
          await test.step(`execute refuses ${refused.label}`, async () => {
            const experimentName = `${testNamespace}-must-not-exist-${Object.keys(refused.customParameters)[0]}`;
            const result = await backendClient.executeExperiments({
              datasetName: dataset.name,
              datasetId: dataset.id,
              projectName: project.name,
              prompts: [
                {
                  model: MODEL,
                  messages: MESSAGES,
                  experimentName,
                  configs: { custom_parameters: refused.customParameters },
                },
              ],
            });

            expect(
              result.status,
              `${refused.label} must be refused rather than dropped (answer: ${result.message})`,
            ).toBe(400);
            expect(result.message, 'the refusal says what it is about').toContain(refused.expect);
            // By name, not merely "something was wrong": with several settings
            // in the box the key is the only thing a user can act on, and a
            // message that named none would say nothing.
            expect(result.message, 'and names the offending setting').toContain(refused.names);
            // The 202 body's own field, asserted before the list read below: a
            // rejection that fired AFTER the experiment row was written would
            // still answer 400, and this is where that shows up first.
            expect(result.experiments, 'a refused submit queues nothing').toEqual([]);
          });
        }

        await test.step('…and the dataset still holds no experiment at all', async () => {
          // The whole set for the dataset rather than a lookup of the five
          // names above: the failure worth catching is a run that started under
          // ANY name, including the auto-generated one a build that lost the
          // request's name would fall back to.
          expect(
            await backendClient.listExperimentsForDataset(dataset.id),
            'five refusals, nothing written',
          ).toEqual([]);
        });

        await test.step('A valid topK is accepted and does create an experiment', async () => {
          // The control that makes every assertion above mean something.
          // Asserted as an acceptance rather than as a completed run: the
          // workspace's Gemini key is a placeholder, so the items will fail
          // against Google — which is downstream of the gate and not this
          // spec's subject.
          const experimentName = `${testNamespace}-accepted-topk`;
          const result = await backendClient.executeExperiments({
            datasetName: dataset.name,
            datasetId: dataset.id,
            projectName: project.name,
            prompts: [
              {
                model: MODEL,
                messages: MESSAGES,
                experimentName,
                configs: { custom_parameters: ACCEPTED },
              },
            ],
          });

          expect(
            result.status,
            `'topK: 40' is one of the twelve settings the record takes, so the gate must not ` +
              `be what stops it (answer: ${result.message})`,
          ).toBe(202);
          expect(result.experiments, 'the accepted submit queued its one variant').toHaveLength(1);
          registerExperimentCleanup(result.experiments[0]!.experimentId, experimentName);

          const experiments = await backendClient.listExperimentsForDataset(dataset.id);
          expect(
            experiments.map((e) => e.name),
            'exactly one experiment exists, and it is the accepted one — so "no experiment ' +
              'created" above is a fact about the refusals, not about this endpoint',
          ).toEqual([experimentName]);
        });
      },
    );
  },
);
