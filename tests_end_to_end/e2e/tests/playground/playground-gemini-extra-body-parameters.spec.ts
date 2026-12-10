import { test, expect, PROVIDER_GROUP, REGISTRY_MODEL } from '@e2e/fixtures';
import { PlaygroundPage } from '@e2e/pom/playground.page';
import {
  captureCompletionBody,
  expectPlaygroundIdle,
} from '@e2e/core/playground-completions';

/**
 * The Gemini and Vertex AI "Extra body parameters" box reaches
 * `custom_parameters` under Google's OWN names, beside the thinking level
 * (OPIK-9367, opik#9823).
 *
 * The box is new on both Gemini panels, and it is the only place a user can set
 * a `GenerateContentConfig` setting Opik does not render a control for. One hop
 * decides whether what they typed arrives intact, and nothing covered it:
 * `getRequestParameters` runs the saved config through `snakeCaseObj`, which is
 * `mapKeys(obj, snakeCase)` and therefore SHALLOW — so the keys inside
 * `custom_parameters` must survive as `topK` and `stopSequences`. A deep
 * snake-casing would send `top_k`, which Google's own API does not read and does
 * not complain about, so the setting would be silently dropped on every run.
 * That is wrongness in the expensive direction: a user tuning `topK` would be
 * billed for answers the parameter never shaped.
 *
 * The thinking level is the other half, and it shares the same map.
 * `sanitizeConfigForRequest` merges `thinking: { level }` INTO
 * `custom_parameters` at request time, while the box deliberately hides that key
 * (`GeminiExtraBodyParameters` omits it from the editor and preserves it across
 * an edit). So the box's text and the request body legitimately differ, and the
 * two can only be wrong relative to each other — a build where the merge
 * replaced the map would drop the user's keys, and one where the box saved over
 * it would drop the level the control still shows.
 *
 * Both provider groups are driven because each is a separate branch all the way
 * down: `PROVIDER_TYPE.GEMINI` and `PROVIDER_TYPE.VERTEX_AI` render the box from
 * their own `renderCatalogPanel` call, and the model id is spelled differently
 * on the wire. They are offered under the same display name, which is why each
 * case names its provider group explicitly.
 *
 * Deterministic and provider-free despite naming a real model: the panel renders
 * off the model identifier, the provider list is answered by the
 * `modelRegistryProviders` fixture's keys, and the completion is short-circuited
 * at the browser by `captureCompletionBody`, so nothing is generated or billed.
 * The named refusals behind the same box — what the BACKEND does with a key it
 * will not take — are `playground-gemini-custom-parameters-gate.spec.ts` and
 * `playground-gemini-extra-body-run-error.spec.ts`, which do reach the server.
 */

/**
 * The two settings typed into the box.
 *
 * Both are in the allowlist both providers share (`GeminiCustomParameters`'s
 * twelve record components), so this spec pins a payload the product actually
 * accepts rather than one the gate would refuse — the sibling gate spec covers
 * refusal. `topK` is the camelCase trap: it is the key a deep snake-casing
 * would mangle into `top_k`. `stopSequences` carries a LIST, so a transform
 * that flattened or re-keyed nested values fails here too, and neither key has
 * a control in the panel, which is the whole reason the box exists.
 */
const EXTRA_BODY = { topK: 40, stopSequences: ['STOP'] } as const;

/** What `{"topK": 40}` must never become. `snakeCaseObj` is shallow; prove it. */
const SNAKE_CASED_KEY = 'top_k';

/**
 * The level picked in the panel, and the shape it must take in the body.
 *
 * `Low` rather than the default `Auto` because Auto is "leave it to the model"
 * and writes NOTHING into `custom_parameters` — the body would then be
 * indistinguishable from one where the merge was lost entirely.
 */
const THINKING_LEVEL_LABEL = 'Low';
const THINKING_IN_BODY = { thinking: { level: 'low' } } as const;

for (const [groupLabel, group, modelPrefix, providerKey] of [
  ['Gemini', PROVIDER_GROUP.gemini, '', 'gemini'],
  ['Vertex AI', PROVIDER_GROUP.vertexAi, 'vertex_ai/', 'vertex-ai'],
] as const) {
  test.describe(
    `Playground — Gemini extra body parameters on ${groupLabel}`,
    { tag: ['@t2-cuj', '@area:playground'] },
    () => {
      test(
        `the box's keys reach custom_parameters verbatim and coexist with the thinking level`,
        { tag: ['@cap:playground.configure-model-settings'] },
        async ({ modelRegistryProviders, project, page }) => {
          expect(
            modelRegistryProviders.providers,
            `the ${groupLabel} registry is selectable`,
          ).toContain(providerKey);

          const playground = new PlaygroundPage(page, project.id);
          const expectedModel = `${modelPrefix}gemini-2.5-flash`;

          await test.step(`Open the playground on ${REGISTRY_MODEL.gemini2} under ${groupLabel}`, async () => {
            await playground.goto();
            await playground.waitForReady();
            await playground.selectModelFromProvider(0, group, REGISTRY_MODEL.gemini2);
            await playground.fillUserMessage('Reply with the single word OK.');
          });

          await test.step('The panel offers the box, and takes the two settings', async () => {
            await playground.openModelParameters(0);
            await expect(
              playground.extraBodyParametersEditor(),
              `the ${groupLabel} parameters panel offers an Extra body parameters box`,
            ).toHaveCount(1);
            await expect(
              playground.thinkingLevelTrigger(),
              'beside the Thinking level control, which the box must not replace',
            ).toHaveCount(1);
            expect(
              await playground.readThinkingLevel(),
              'the level starts at the model default',
            ).toBe('Auto');

            await playground.setExtraBodyParameters(JSON.stringify(EXTRA_BODY));
            await playground.closeModelParameters();
          });

          await test.step('…and the run sends them under Google’s own names', async () => {
            const body = await captureCompletionBody(page, () => playground.clickRun());

            expect(body.model, 'the request names the model with this provider’s spelling').toBe(
              expectedModel,
            );
            // The whole map, not a containment check: a `custom_parameters`
            // that also carried a key the user never typed — a stray
            // `thinking` while the level is Auto, say — is exactly the defect
            // the next two steps are about, and `toEqual` is what refuses it.
            expect(
              body.custom_parameters,
              'the two settings arrive verbatim, in camelCase, and nothing else does',
            ).toEqual(EXTRA_BODY);
            // Belt and braces on the shallowness of `snakeCaseObj`: the mangled
            // spelling must appear neither inside the map nor hoisted beside it.
            expect(
              Object.keys(body.custom_parameters as Record<string, unknown>),
              `"topK" must not be snake-cased — Google reads neither "${SNAKE_CASED_KEY}" nor an error`,
            ).not.toContain(SNAKE_CASED_KEY);
            expect(Object.keys(body), 'and nothing leaked to the top level either').not.toContain(
              SNAKE_CASED_KEY,
            );

            await expectPlaygroundIdle(page);
          });

          await test.step(`Setting the Thinking level to ${THINKING_LEVEL_LABEL} leaves the box alone`, async () => {
            await playground.openModelParameters(0);
            await playground.selectThinkingLevel(THINKING_LEVEL_LABEL);

            // The box is the user's view of what they typed, and the level is
            // merged in behind it — so a build that wrote the level into the
            // editor would show the user a `thinking` key they cannot remove.
            expect(
              JSON.parse(await playground.readExtraBodyParameters()),
              'the editor still shows the two typed settings and no thinking key',
            ).toEqual(EXTRA_BODY);
            await playground.closeModelParameters();
          });

          await test.step('…while the body now carries the level AND the two settings', async () => {
            const body = await captureCompletionBody(page, () => playground.clickRun());

            expect(
              body.custom_parameters,
              'the merge adds the level without taking the user’s keys with it',
            ).toEqual({ ...EXTRA_BODY, ...THINKING_IN_BODY });

            await expectPlaygroundIdle(page);
          });

          await test.step('Clearing the box drops its keys and keeps the level', async () => {
            await playground.openModelParameters(0);
            await playground.setExtraBodyParameters('');

            expect(
              await playground.readExtraBodyParameters(),
              'the editor is empty — the placeholder is not a value',
            ).toBe('');
            expect(
              await playground.readThinkingLevel(),
              'and the level the box never showed is still the one that was picked',
            ).toBe(THINKING_LEVEL_LABEL);
            await playground.closeModelParameters();
          });

          await test.step('…and the body is the level alone', async () => {
            const body = await captureCompletionBody(page, () => playground.clickRun());

            // Exactly the level: a cleared box that left `custom_parameters`
            // holding its old keys would keep sending settings the user has
            // deleted, and one that dropped the whole map would lose the level
            // the panel still displays.
            expect(
              body.custom_parameters,
              'an emptied box leaves the thinking level and nothing else',
            ).toEqual(THINKING_IN_BODY);
          });
        },
      );
    },
  );
}
