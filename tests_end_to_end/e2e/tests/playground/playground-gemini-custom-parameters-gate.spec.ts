import { test, expect } from '@e2e/fixtures';
import type { BackendClient } from '@e2e/core/backend';

/**
 * The backend's own acceptance of the Gemini settings the Playground's Extra
 * body parameters box can hold (OPIK-9367, opik#9823).
 *
 * `GeminiCustomParameters.parse` reads `custom_parameters` STRICTLY — through
 * the new `JsonUtils.readValueStrictly` — so a key that is not one of the twelve
 * settings both providers take, or a value that does not fit one, is refused
 * with a 400 that names it. The alternative, which is what a lenient read does
 * and what shipping this wrong would restore, is to DROP the key: Google answers
 * a `GenerateContentConfig` it does not recognise with a completion and no
 * complaint, so a misspelt `top_k` would cost a billed run that the setting
 * never shaped and leave the user nothing to debug with.
 *
 * API-level and no page is opened, deliberately. `validateRequest` runs on the
 * BLOCKING `POST /v1/private/chat/completions`, which is the path this
 * capability names, and it runs before any provider is contacted — so every
 * assertion below is free, needs no working credential, and cannot be made
 * flaky by a provider. `@cap:playground.model-parameter-gate` is the backend
 * gate; the box that feeds it is `configure-model-settings` and is covered by
 * `playground-gemini-extra-body-parameters.spec.ts`, whose specs all fulfil the
 * completion in the browser and so never reach this gate at all. The gate's
 * rendering on the Playground's own STREAMING path is a third thing again, and
 * is `playground-gemini-extra-body-run-error.spec.ts`.
 *
 * ## Why both providers, and why a control on each claim
 *
 * The refusal reaches a Google AI Studio request through
 * `GeminiChatModelMapper`'s `@AfterMapping` and a Vertex AI one through
 * `VertexAIClientGenerator`, which are separate call sites that happen to share
 * one allowlist — the shape opik#9823 settled on after first giving the two
 * providers their own. So "the key is refused" and "the two providers refuse the
 * SAME set" are different claims, and the second is the one that fails if a
 * branch drifts; both are asserted.
 *
 * Each refusal also carries a control, because a negative alone is satisfied by
 * a build that refuses everything: a valid `topK` must get PAST the gate (and
 * then fail on the placeholder credential, which is how we know it got there),
 * and a `mediaResolution` value langchain4j's client does have a constant for
 * must not be refused either.
 */

/** `GeminiCustomParameters.toBadRequest`, for an unrecognised property. */
const UNSUPPORTED_SETTING = 'Unsupported Gemini setting in custom_parameters';

/** `GeminiChatModelMapper.aiStudioValue`, for a value its enums have no constant for. */
const AI_STUDIO_VALUE =
  "Gemini setting value in custom_parameters can't be sent to Google AI Studio";

/**
 * The twelve record components of `GeminiCustomParameters`, which is the set
 * both providers accept and the set the refusal quotes back.
 *
 * Asserted as a whole rather than spot-checked: the list IS the actionable half
 * of the message — it is what tells a user who misspelt a key what to write
 * instead — and a build that quoted a shorter one would still name the offending
 * key and still pass every "the message mentions my key" assertion.
 */
const SUPPORTED_SETTINGS = [
  'temperature',
  'topP',
  'topK',
  'seed',
  'frequencyPenalty',
  'presencePenalty',
  'maxOutputTokens',
  'stopSequences',
  'responseLogprobs',
  'logprobs',
  'mediaResolution',
  'safetySettings',
] as const;

/** The same Gemini 2.5 Flash, as each provider spells it on the wire. */
const MODEL = {
  aiStudio: 'gemini-2.5-flash',
  vertexAi: 'vertex_ai/gemini-2.5-flash',
} as const;

/**
 * Keys refused on BOTH providers, each standing for a different reason the
 * strict read exists.
 *
 * `top_k` is the misspelling that matters most in practice: it is `topK` written
 * the way every other parameter in an Opik request body is written, and the
 * frontend's own `snakeCaseObj` would produce it if it were not shallow — so
 * this is the exact key a regression upstream would send.
 *
 * `systemInstruction` is a setting Opik builds from the request's own messages.
 * It is a real `GenerateContentConfig` field, so a build that allowlisted
 * "whatever Google takes" would accept it and let a caller replace the prompt
 * out of sight; it is refused for being Opik's to set, not for being unknown to
 * Google.
 */
const REFUSED_ON_BOTH = [
  { label: 'a key written in snake_case', key: 'top_k', value: 40 },
  {
    label: 'a setting Opik builds from the request',
    key: 'systemInstruction',
    value: { parts: [{ text: 'be brief' }] },
  },
] as const;

/**
 * Ask the gate about one payload, and fail loudly on an answer that means the
 * probe never reached it.
 *
 * The provider-key lookup runs BEFORE the gate, so on a workspace with no key
 * for the provider every payload alike answers "API key not configured" — which
 * would otherwise read downstream as "the gate accepted this", the opposite of
 * the truth. `modelRegistryProviders` is the fixture that rules it out.
 */
async function askGate(
  backendClient: BackendClient,
  model: string,
  customParameters: Record<string, unknown>,
): Promise<{ status: number; message: string }> {
  return test.step(`POST ${model} with ${JSON.stringify(customParameters)}`, async () => {
    const { status, message } = await backendClient.postChatCompletion({
      model,
      customParameters,
    });
    expect(
      message,
      `the workspace needs a provider key before the gate is reachable at all — the key ` +
        `lookup runs first. Request the modelRegistryProviders fixture.`,
    ).not.toContain('API key not configured');
    return { status, message: message ?? '' };
  });
}

/** The settings a refusal quoted back, parsed out of its `supported '[…]'` tail. */
function quotedSupportedSettings(message: string): string[] {
  const quoted = /supported '\[([^\]]*)\]'/.exec(message);
  expect(
    quoted,
    `the refusal must quote the settings it does take — without the list a user who ` +
      `misspelt a key has nothing to correct it from (message: ${message})`,
  ).not.toBeNull();
  return quoted![1]!
    .split(',')
    .map((setting) => setting.trim())
    .filter((setting) => setting.length > 0);
}

test.describe(
  'Playground — the Gemini custom_parameters gate',
  { tag: ['@t2-cuj', '@area:playground'] },
  () => {
    test(
      'a setting Gemini is not sent is refused by name on both providers, while a valid one reaches the provider',
      { tag: ['@cap:playground.model-parameter-gate'] },
      async ({ modelRegistryProviders, backendClient }) => {
        expect(modelRegistryProviders.providers, 'both Google registries are keyed').toEqual(
          expect.arrayContaining(['gemini', 'vertex-ai']),
        );

        /** Each provider's quoted allowlist, compared against each other below. */
        const quotedByProvider: Record<string, string[]> = {};

        for (const [providerLabel, model] of [
          ['Google AI Studio', MODEL.aiStudio],
          ['Vertex AI', MODEL.vertexAi],
        ] as const) {
          for (const refused of REFUSED_ON_BOTH) {
            await test.step(`${providerLabel} refuses ${refused.label} by name`, async () => {
              const { status, message } = await askGate(backendClient, model, {
                [refused.key]: refused.value,
              });

              expect(
                status,
                `${providerLabel} must refuse '${refused.key}' rather than dropping it ` +
                  `(got: ${message})`,
              ).toBe(400);
              expect(message, 'the refusal says what it is about').toContain(UNSUPPORTED_SETTING);
              // By name, not merely "something was wrong": the key is the only
              // thing a user can act on, and with several settings in the box
              // a message that named none would say nothing.
              expect(message, 'and names the offending key').toContain(`key '${refused.key}'`);

              const quoted = quotedSupportedSettings(message);
              expect(
                [...quoted].sort(),
                'the refusal quotes exactly the settings the provider does take',
              ).toEqual([...SUPPORTED_SETTINGS].sort());
              quotedByProvider[providerLabel] = quoted;
            });
          }

          await test.step(`${providerLabel} lets a valid topK through to the provider`, async () => {
            // The control that makes every refusal above mean something:
            // without it, "a bad key is refused" is equally satisfied by a
            // build that refuses every request that carries custom_parameters
            // at all. The run then fails on the placeholder credential, which
            // is proof it got past the gate — so the assertion is on the
            // ABSENCE of a custom_parameters complaint rather than on a 2xx,
            // which this workspace can never produce.
            const { message } = await askGate(backendClient, model, { topK: 40 });

            expect(
              message,
              `'topK' is one of the twelve settings ${providerLabel} takes, so the gate must ` +
                `not be what stops it`,
            ).not.toContain('custom_parameters');
          });
        }

        await test.step('Both providers enforce the same allowlist', async () => {
          // The claim the shared `GeminiCustomParameters` record exists to
          // make. Asserted as the quoted lists being identical rather than
          // each matching the constant above, so a change that moved both
          // providers onto a new set together is one edit here, while a change
          // that moved only one fails whatever the new set is.
          expect(
            quotedByProvider['Vertex AI'],
            'one record serves both call sites — a branch that drifted would quote its own list',
          ).toEqual(quotedByProvider['Google AI Studio']);
        });
      },
    );

    test(
      'Google AI Studio refuses a setting VALUE that Vertex AI accepts',
      { tag: ['@cap:playground.model-parameter-gate'] },
      async ({ modelRegistryProviders, backendClient }) => {
        expect(modelRegistryProviders.providers, 'both Google registries are keyed').toEqual(
          expect.arrayContaining(['gemini', 'vertex-ai']),
        );

        // langchain4j's `GeminiMediaResolutionLevel` is narrower than Google's
        // own enum: it has no TINY. Vertex AI goes through Google's client and
        // takes it, so this value is the one place the two providers legitimately
        // disagree — which makes it the discriminating case for the whole gate.
        // A spec asserting only on unknown KEYS would pass against a build that
        // lost the AI Studio narrowing entirely and started sending TINY to a
        // client that cannot express it.
        const refusedValue = 'MEDIA_RESOLUTION_TINY';
        const acceptedValue = 'MEDIA_RESOLUTION_LOW';

        await test.step(`Google AI Studio refuses mediaResolution ${refusedValue}`, async () => {
          const { status, message } = await askGate(backendClient, MODEL.aiStudio, {
            mediaResolution: refusedValue,
          });

          expect(status, 'refused, not silently downgraded to a level it can send').toBe(400);
          expect(message, 'the refusal says which provider cannot take it').toContain(
            AI_STUDIO_VALUE,
          );
          expect(message, 'and names the setting').toContain("key 'mediaResolution'");
          // The VALUE too: `mediaResolution` is an allowed key, so a message
          // that named only the key would read as "this setting is not
          // supported" and send the user looking for the wrong fix.
          expect(message, 'and the value it cannot take').toContain(`value '${refusedValue}'`);
        });

        await test.step(`Vertex AI accepts the same ${refusedValue}`, async () => {
          const { message } = await askGate(backendClient, MODEL.vertexAi, {
            mediaResolution: refusedValue,
          });

          // Past the gate: the only thing left to stop it is the placeholder
          // service-account key, and that it is what answers is the proof.
          expect(
            message,
            'Vertex AI reaches Google through its own client and takes a level AI Studio cannot',
          ).not.toContain('custom_parameters');
        });

        await test.step(`Google AI Studio accepts ${acceptedValue}`, async () => {
          // The control for the first step: without it, "AI Studio refuses
          // MEDIA_RESOLUTION_TINY" is equally satisfied by a build that
          // refuses `mediaResolution` outright — which is a different defect
          // with the opposite fix.
          const { message } = await askGate(backendClient, MODEL.aiStudio, {
            mediaResolution: acceptedValue,
          });

          expect(
            message,
            `${acceptedValue} is a level langchain4j's client can express, so the narrowing ` +
              `must let it through`,
          ).not.toContain('custom_parameters');
        });
      },
    );
  },
);
