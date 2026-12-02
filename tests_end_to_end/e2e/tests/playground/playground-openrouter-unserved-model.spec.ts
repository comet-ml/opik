import {
  test,
  expect,
  openRouterGroupLabel,
  openRouterUnavailableReason,
  REGIONAL_REGION,
} from '@e2e/fixtures';
import {
  EMPTY_MODEL_PICKER_TEXT,
  modelPickerShows,
  PlaygroundPage,
} from '@e2e/pom/playground.page';

/**
 * A Playground card persisted on an OpenRouter model the server's region stops
 * serving keeps that model and says why, instead of being silently rewritten
 * (opik#9882, OPIK-9028).
 *
 * This is the half of the region filter a user actually runs into. They pick a
 * model while the workspace's OpenRouter key points at `openrouter.ai`, an
 * administrator later repoints it at `eu.openrouter.ai`, and their saved card is
 * now on a model the host will refuse. #9882's answer is to leave the selection
 * alone — the model stays resolvable even though no picker offers it — and to
 * render `getModelUnavailableReason`'s line next to it, on
 * `data-testid="model-unavailable-reason"`.
 *
 * ## Why it is worth a permanent spec
 *
 * Both of the other things the product could do here are silently wrong, and in
 * opposite directions:
 *
 *  - A card that quietly swapped the model would run something the user never
 *    picked, at a price they never agreed to, and the picker would look
 *    perfectly normal afterwards.
 *  - A card that kept the model with NO warning would look perfectly normal
 *    too, and fail only at request time — one run at a time, with an error from
 *    OpenRouter rather than from Opik.
 *
 * So the pair of assertions is the point: the stored `{model, provider}` is
 * untouched AND the reason is on screen. Either one alone is satisfied by a
 * behaviour nobody wants.
 *
 * ## Relationship to the two specs next to it
 *
 * `playground-unlisted-model-hydration.spec.ts` asserts the same trigger
 * fallback for a model the registry serves but no picker LISTS (`opik#9277`'s
 * missing `label`). That is a different cause with no reason line at all: an
 * unlabelled model is unavailable to the picker, not to the host, so
 * `getModelUnavailableReason` correctly says nothing about it. Here the model is
 * labelled and would be offered — it is the region that removes it — which is
 * why the reason is mandatory rather than absent.
 *
 * `playground-openrouter-region-models.spec.ts` covers which models the picker
 * OFFERS. Nothing there is persisted, so it cannot see what happens to a
 * selection that was made before the region changed.
 *
 * ## Why the region is shown to the browser rather than moved
 *
 * The region follows the workspace's single OpenRouter `base_url`, which is one
 * row for the whole workspace — moving it would change the region for every
 * spec running in parallel, including the Jev rule specs a regional region
 * refuses with a 400. The `openRouterRegionModels` fixture's header has the
 * full argument; `provider-openrouter-region.spec.ts` covers the server
 * resolving a host to a region, which is the part a stub cannot.
 *
 * Free and deterministic: the model is whatever the registry refuses first in
 * `eu`, never a named id (`sync_provider_models.py --regions-only` rewrites
 * every `regions` line each release), and Run is never pressed — so no
 * completion is built for it and nothing reaches OpenRouter.
 */
test.describe(
  'Playground — a stored model the server region no longer serves',
  { tag: ['@t2-cuj', '@area:playground'] },
  () => {
    test.use({ viewport: { width: 1600, height: 900 } });

    test(
      'keeps the stored model and names the region that refuses it, rather than rewriting it',
      { tag: ['@cap:playground.openrouter-region-unavailable-model'] },
      async ({ page, project, openRouterRegionModels }) => {
        const playground = new PlaygroundPage(page, project.id);
        const { unservedModel } = openRouterRegionModels;
        const globalGroup = openRouterGroupLabel('global');
        const regionalGroup = openRouterGroupLabel(REGIONAL_REGION);
        const servedModel = openRouterRegionModels.servedLabels(REGIONAL_REGION)[0];
        const expectedReason = openRouterUnavailableReason(REGIONAL_REGION);

        await test.step('Open the Playground on a global host', async () => {
          // Stubbed before the navigation: the region query holds its answer
          // for five minutes, so a stub installed on a live page is not read
          // again until the app remounts. Pinned to `global` rather than left
          // to the deployment, because the selection below has to be possible —
          // a deployment that is already regional would not offer this model at
          // all, and the step would fail for a reason that is not the subject.
          await openRouterRegionModels.serveRegion('global');
          await playground.goto();
          await playground.waitForReady();
        });

        await test.step(`Select "${unservedModel}" from the ${globalGroup} group`, async () => {
          await playground.selectModelFromProvider(0, globalGroup, unservedModel);
          await expect(
            playground.modelPickerTrigger(0),
            'the card is on the model that was clicked',
          ).toHaveText(modelPickerShows(unservedModel));
        });

        await test.step('The card really persisted on it, and nothing warns about it', async () => {
          // The premise, read out of the store rather than inferred from the
          // trigger: the assertion after the reload is that this pair is
          // UNCHANGED, and a pair that was never written would make that
          // comparison a tautology.
          expect(
            await playground.readStoredModel(),
            'PLAYGROUND_STATE holds the selected model and its provider',
          ).toEqual({ model: unservedModel, provider: 'openrouter' });
          // The control for the reason line: a global host serves everything,
          // so the element must not merely be empty — `PromptModelSelect`
          // mounts it only when there is a reason, which is why this is a
          // count and not a text comparison.
          await expect(
            playground.modelUnavailableReason(0),
            'a global host refuses nothing, so there is no reason to show',
          ).toHaveCount(0);
        });

        await test.step(`Show the browser a '${REGIONAL_REGION}' host and reload`, async () => {
          await openRouterRegionModels.serveRegion(REGIONAL_REGION);
          await playground.goto();
          await playground.waitForReady();
        });

        await test.step(`The trigger still reads "${unservedModel}"`, async () => {
          // `toHaveText` retries, so a trigger that hydrates once the registry
          // and region queries resolve is waited for rather than raced. The
          // match is end-anchored: a non-emptiness check would also pass for
          // `'${EMPTY_MODEL_PICKER_TEXT}'`, and a substring one for a longer id
          // the picker had substituted.
          await expect(
            playground.modelPickerTrigger(0),
            `a model the region does not serve must stay on the card verbatim — not ` +
              `'${EMPTY_MODEL_PICKER_TEXT}', and not another model`,
          ).toHaveText(modelPickerShows(unservedModel));
        });

        await test.step('And the reason names the region that refuses it', async () => {
          await expect(
            playground.modelUnavailableReason(0),
            'the whole wording, not just its presence: a user who cannot tell WHICH region ' +
              'refused the model cannot act on the line',
          ).toHaveText(expectedReason);
        });

        await test.step('The stored model was not rewritten', async () => {
          // The half that matters for the user's data, and the one the trigger
          // cannot show: a mount that kept the id on screen while writing a
          // different one back would have the next ordinary edit save the
          // substitute. Asserted as the whole pair, because losing the provider
          // alone would route the model somewhere else.
          expect(
            await playground.readStoredModel(),
            'the mount left PLAYGROUND_STATE exactly as the selection wrote it',
          ).toEqual({ model: unservedModel, provider: 'openrouter' });
        });

        await test.step('The picker no longer offers it — while offering one the region serves', async () => {
          // What makes the trigger above a FALLBACK rather than an ordinary
          // selection: the option it names is not in the list. The served model
          // is the control, asserted first — "no option matches" is equally
          // true of a list that never loaded, so without it the absence proves
          // nothing.
          await playground.openModelPicker(0);

          await playground.searchModelOptions(servedModel);
          await expect(
            playground.modelOptionGroup(regionalGroup).getByRole('option', {
              name: servedModel,
              exact: true,
            }),
            `the ${regionalGroup} group offers '${servedModel}', so it really is populated`,
          ).toHaveCount(1);

          await playground.searchModelOptions(unservedModel);
          await expect(
            playground.modelOption(unservedModel),
            `'${unservedModel}' is on the card and in no option list, which is what the ` +
              'reason line is there to explain',
          ).toHaveCount(0);
        });
      },
    );
  },
);
