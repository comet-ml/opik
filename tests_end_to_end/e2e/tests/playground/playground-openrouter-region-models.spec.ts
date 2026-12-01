import { test, expect, openRouterGroupLabel, REGIONAL_REGION } from '@e2e/fixtures';
import { PlaygroundPage } from '@e2e/pom/playground.page';

/**
 * A search term every OpenRouter id matches and no other provider's label does.
 *
 * The picker renders its groups as flat, labelled `SelectGroup`s only while the
 * search box holds text — with it empty each provider is one row whose options
 * live in a hover popover — so reading a whole group needs a term that filters
 * nothing out of it. Every OpenRouter id is `vendor/model`, and no labelled
 * `openai`, `anthropic`, `gemini` or `vertex-ai` row carries a slash at all, so
 * this leaves the OpenRouter group whole and brings nothing of theirs with it.
 * A Custom provider another spec seeded could match, but it lands in its OWN
 * group and every read here is scoped to OpenRouter's.
 */
const EVERY_OPEN_ROUTER_ID = '/';

/**
 * The Playground offers only the OpenRouter models the server's region serves,
 * and names the group for that region (opik#9882, OPIK-9028).
 *
 * OpenRouter serves different subsets of its catalog on `openrouter.ai`,
 * `eu.openrouter.ai` and `us.openrouter.ai` — 365 labelled models on Global
 * against 89 in the EU, on this deployment's registry. Before #9882 every
 * picker offered all of them whatever the host was, so a user on a regional
 * deployment could pick a model their server would refuse, and found out only
 * when a run failed. #9882 records each model's `regions` in the registry
 * (`GET /v1/private/llm/models`) and has `useLLMProviderModelsData` drop the
 * ones the workspace's region does not serve.
 *
 * ## Why this is worth a permanent spec, and why no existing one reaches it
 *
 * The failure is silent in both directions. An under-eager filter offers models
 * the host will refuse — the pre-#9882 behaviour, visible only as a failed run.
 * An over-eager one hides models the host does serve, and a model that is
 * simply not in a list leaves no trace at all: nothing says "275 models were
 * removed", so a region predicate that started matching nothing would read as
 * an ordinary catalog.
 *
 * `playground-model-picker-scroll.spec.ts` and
 * `playground-unlisted-model-hydration.spec.ts` are the estate's only specs
 * that read this picker's option list, and neither can see this: the scroll one
 * filters to a Custom provider's 30 seeded models, and the hydration one asks
 * about one id at a time. Both would pass whether the region filter worked or
 * removed everything.
 *
 * ## The two tests, and why neither alone is enough
 *
 * The first reads the region the DEPLOYMENT reports and asserts the picker
 * against it, so it ties the rendering to the server's own answer — the half a
 * stub can say nothing about. On a default install that answer is `global`,
 * where the filter correctly removes nothing, so on its own it would pass over
 * a filter that had stopped working.
 *
 * The second answers the region query in the browser, which is what makes the
 * regional branch reachable on any deployment, and drives BOTH legs so each is
 * the other's control: the same id must be absent under `eu` and offered under
 * `global`. A one-legged version would be satisfied by a picker that offered
 * nothing, or everything, on both.
 *
 * The region is stubbed rather than moved because it follows the workspace's
 * single OpenRouter key; see the `openRouterRegionModels` fixture for why that
 * row must stay where it is, and `provider-openrouter-region.spec.ts` for the
 * resolution of a host to a region, which is the part this cannot cover.
 *
 * Free and deterministic: every expectation is computed from the registry's own
 * answer before the browser opens — never from a named model, because
 * `scripts/sync_provider_models.py --regions-only` regenerates every `regions`
 * line each release — and Run is never pressed, so no completion is built and
 * nothing reaches OpenRouter.
 */
test.describe(
  'Playground — the OpenRouter models a server region serves',
  { tag: ['@t2-cuj', '@area:playground'] },
  () => {
    test.use({ viewport: { width: 1600, height: 900 } });

    test(
      "the picker lists exactly the models the region the server reports serves, under that region's name",
      { tag: ['@cap:playground.openrouter-region-models'] },
      async ({ page, project, openRouterRegionModels }) => {
        const playground = new PlaygroundPage(page, project.id);
        const region = openRouterRegionModels.deploymentRegion;
        const expectedGroup = openRouterGroupLabel(region);
        const expectedLabels = openRouterRegionModels.servedLabels(region);

        await test.step('Open the Playground model picker', async () => {
          await playground.goto();
          await playground.waitForReady();
          await playground.openModelPicker(0);
          await playground.searchModelOptions(EVERY_OPEN_ROUTER_ID);
        });

        await test.step(`The group is named "${expectedGroup}" for region '${region}'`, async () => {
          await expect(
            playground.modelOptionGroup(expectedGroup),
            `region '${region}' must name the group "${expectedGroup}"`,
          ).toHaveCount(1);
        });

        await test.step(`It offers the ${expectedLabels.length} models '${region}' serves, and no others`, async () => {
          // The count first, as a retrying assertion: the option list remounts
          // when /llm/models resolves, so a one-shot read can catch it
          // mid-rebuild. Then the whole collection, because "every model the
          // region serves is offered" and "nothing else is" are two halves of
          // one claim and only an equality makes the second.
          await expect(
            playground.modelOptionGroup(expectedGroup).getByRole('option'),
            `the group lists exactly the ${expectedLabels.length} models the registry serves in ` +
              `'${region}'`,
          ).toHaveCount(expectedLabels.length);
          expect(
            await playground.offeredModelLabels(expectedGroup),
            'the models offered are exactly the ones the registry serves here — a model ' +
              'offered that the host refuses fails only when a run is attempted',
          ).toEqual(expectedLabels);
        });
      },
    );

    test(
      'a regional server drops the models it does not serve, and a global one keeps every one',
      { tag: ['@cap:playground.openrouter-region-models'] },
      async ({ page, project, openRouterRegionModels }) => {
        const playground = new PlaygroundPage(page, project.id);
        const { unservedModel, allLabels } = openRouterRegionModels;
        const regionalGroup = openRouterGroupLabel(REGIONAL_REGION);
        const globalGroup = openRouterGroupLabel('global');
        const regionalLabels = openRouterRegionModels.servedLabels(REGIONAL_REGION);
        const refusedLabels = openRouterRegionModels.unservedLabels(REGIONAL_REGION);

        await test.step(`Open the picker on a '${REGIONAL_REGION}' host`, async () => {
          // Before the navigation: the region query holds its answer for five
          // minutes, so a stub installed on a live page is not read until the
          // app remounts.
          await openRouterRegionModels.serveRegion(REGIONAL_REGION);
          await playground.goto();
          await playground.waitForReady();
          await playground.openModelPicker(0);
          await playground.searchModelOptions(EVERY_OPEN_ROUTER_ID);
        });

        await test.step(`The group is "${regionalGroup}", not plain "${globalGroup}"`, async () => {
          await expect(
            playground.modelOptionGroup(regionalGroup),
            'a regional host names its region where models are picked, so a user can see ' +
              'which catalog they are choosing from',
          ).toHaveCount(1);
          await expect(
            playground.modelOptionGroup(globalGroup),
            'and the plain label is gone — the two are different groups, so this is the ' +
              'half that says the suffix was added rather than duplicated',
          ).toHaveCount(0);
        });

        await test.step(
          `It offers the ${regionalLabels.length} models '${REGIONAL_REGION}' serves, dropping ${refusedLabels.length}`,
          async () => {
            await expect(
              playground.modelOptionGroup(regionalGroup).getByRole('option'),
              `exactly the ${regionalLabels.length} models the registry serves in ` +
                `'${REGIONAL_REGION}'`,
            ).toHaveCount(regionalLabels.length);
            expect(
              await playground.offeredModelLabels(regionalGroup),
              'exactly the served set — this is what separates "the region filter works" ' +
                'from "the filter removed the right NUMBER of models"',
            ).toEqual(regionalLabels);
          },
        );

        await test.step(`Searching for "${unservedModel}" by name finds nothing either`, async () => {
          // Implied by the equality above, and asserted anyway because it is
          // the sharper claim: the search box reads from the same filtered map,
          // so a user who knows the id they want still cannot reach it. This is
          // also the exact id the global leg below must offer, which is what
          // makes the pair a control rather than two independent checks.
          await playground.searchModelOptions(unservedModel);
          await expect(
            playground.modelOption(unservedModel),
            `'${unservedModel}' is a labelled model this registry does NOT serve in ` +
              `'${REGIONAL_REGION}', so no picker there may offer it`,
          ).toHaveCount(0);
        });

        await test.step('Show the browser a global host and reload', async () => {
          await page.keyboard.press('Escape');
          await expect(page.getByRole('listbox'), 'the picker closed').toHaveCount(0);
          await openRouterRegionModels.serveRegion('global');
          await playground.goto();
          await playground.waitForReady();
          await playground.openModelPicker(0);
        });

        await test.step(`"${unservedModel}" is offered again on a global host`, async () => {
          await playground.searchModelOptions(unservedModel);
          await expect(
            playground.modelOption(unservedModel),
            'the control: the same id the regional leg could not reach is offered here, so ' +
              'its absence there was the region and not a list that failed to load',
          ).toHaveCount(1);
        });

        await test.step(`And the group is plain "${globalGroup}" offering all ${allLabels.length} models`, async () => {
          await playground.searchModelOptions(EVERY_OPEN_ROUTER_ID);
          await expect(
            playground.modelOptionGroup(globalGroup),
            'a global host names no region',
          ).toHaveCount(1);
          await expect(
            playground.modelOptionGroup(regionalGroup),
            'and carries no regional suffix',
          ).toHaveCount(0);
          await expect(
            playground.modelOptionGroup(globalGroup).getByRole('option'),
            `all ${allLabels.length} labelled models, the ${refusedLabels.length} a regional ` +
              'host refuses included',
          ).toHaveCount(allLabels.length);
          expect(
            await playground.offeredModelLabels(globalGroup),
            'a global host filters nothing — not even a model served in no region at all, ' +
              'because only a regional region can refuse one',
          ).toEqual(allLabels);
        });
      },
    );
  },
);
