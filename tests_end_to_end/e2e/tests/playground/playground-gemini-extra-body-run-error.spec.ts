import { test, expect, PROVIDER_GROUP, REGISTRY_MODEL } from '@e2e/fixtures';
import { PlaygroundPage } from '@e2e/pom/playground.page';
import { isChatCompletion } from '@e2e/core/playground-completions';

/**
 * A Gemini extra-body key the provider is not sent still names itself on
 * screen, on the path the Playground actually uses (OPIK-9367, opik#9823).
 *
 * This is the hop neither sibling spec can see, and it is a real gap rather
 * than a third rendering of the same thing:
 *
 *   - `playground-gemini-extra-body-parameters.spec.ts` fulfils
 *     `POST /v1/private/chat/completions` in the browser, so it never reaches
 *     the backend and never sees a refusal at all;
 *   - `playground-gemini-custom-parameters-gate.spec.ts` drives the BLOCKING
 *     endpoint, which is the only path `ChatCompletionService.validateRequest`
 *     runs on — and the Playground never sends `stream: false`.
 *
 * On the streaming path the refusal leaves by a different door: the request
 * answers HTTP **200** and the 400 arrives as an SSE event, because
 * `GeminiChatModelMapper`'s `@AfterMapping` (AI Studio) and
 * `VertexAIClientGenerator` (Vertex AI) both parse the settings while BUILDING
 * the client, before Google is contacted, and the `BadRequestException` is
 * delivered in-stream. A build that lost that delivery would pass the gate spec
 * in full while every Playground user got a generic failure with no key in it —
 * which is the one thing they could have acted on. The estate has a worked
 * precedent for exactly this divergence: see the `test.fail()` half of
 * `playground-provider-error-envelope.spec.ts`, where the streaming path drops
 * the provider's message and downgrades its status.
 *
 * ## The cross-surface assertion
 *
 * The expected text is not hardcoded. Each test asks the BLOCKING endpoint
 * first, checks that answer is a real named refusal, and then requires the
 * Playground's tag to render that same message verbatim. So the test states the
 * contract the two paths have to each other — a wording change on one side
 * fails here rather than silently leaving the UI quoting something else — and
 * "both paths are broken the same way" cannot pass it, since the API answer is
 * asserted on its own terms before it is used as the expectation.
 *
 * Deterministic and provider-free: the refusal fires before any Google call, so
 * the placeholder keys `modelRegistryProviders` ensures are enough and nothing
 * is generated or billed.
 *
 * NOT asserted here: the AI-Studio-only refusal of a legal key's VALUE
 * (`mediaResolution: MEDIA_RESOLUTION_TINY`). It is covered at the API in the
 * gate spec, where the Vertex AI half has a clean control; through the UI the
 * Vertex AI side would fail on the placeholder credential instead, whose message
 * is a property of the fixture rather than of this change.
 */

/** `GeminiCustomParameters.toBadRequest`, for an unrecognised property. */
const UNSUPPORTED_SETTING = 'Unsupported Gemini setting in custom_parameters';

/**
 * The key typed into the box.
 *
 * A plain misspelling of `topK`, chosen over a key Google knows but Opik
 * withholds: a user who typed this has made the mistake the named refusal
 * exists for, and the message's job is to let them find it without reading the
 * source. It is refused for both providers by one shared allowlist.
 */
const MISSPELT_KEY = 'tpoK';

for (const [groupLabel, group, providerKey] of [
  ['Gemini', PROVIDER_GROUP.gemini, 'gemini'],
  ['Vertex AI', PROVIDER_GROUP.vertexAi, 'vertex-ai'],
] as const) {
  test.describe(
    `Playground — a refused extra body key on ${groupLabel}`,
    { tag: ['@t2-cuj', '@area:playground'] },
    () => {
      test(
        'the streaming run surfaces the named refusal, the same one the blocking endpoint gives',
        {
          tag: [
            '@cap:playground.model-parameter-gate',
            // The gate is the subject, but the last two steps assert what a
            // FAILED RUN SAYS on screen — the `Run failed: <message>` tag, the
            // absence of a model answer beside it, and the tooltip carrying the
            // whole message. That is `run-error-info`'s own surface, asserted
            // here on the streaming path; without the tag the work is invisible
            // to the coverage map.
            '@cap:playground.run-error-info',
          ],
        },
        async ({ modelRegistryProviders, backendClient, project, page }) => {
          expect(
            modelRegistryProviders.providers,
            `the ${groupLabel} registry is selectable`,
          ).toContain(providerKey);

          const model = `${group === PROVIDER_GROUP.vertexAi ? 'vertex_ai/' : ''}gemini-2.5-flash`;
          const customParameters = { [MISSPELT_KEY]: 40 };

          const expectedMessage = await test.step(
            'The blocking endpoint refuses the key by name',
            async () => {
              const { status, message } = await backendClient.postChatCompletion({
                model,
                customParameters,
              });

              expect(
                message,
                'the workspace needs a provider key before the gate is reachable — the key ' +
                  'lookup runs first',
              ).not.toContain('API key not configured');
              expect(status, 'the blocking path answers an HTTP 400').toBe(400);
              // Asserted on its own terms before it becomes the UI's
              // expectation, so "both paths say the same wrong thing" cannot
              // satisfy the comparison below.
              expect(message, 'and says what it is about').toContain(UNSUPPORTED_SETTING);
              expect(message, 'naming the key the user mistyped').toContain(
                `key '${MISSPELT_KEY}'`,
              );
              expect(message, 'and quoting the settings they could have written').toMatch(
                /supported '\[[^\]]*topK[^\]]*\]'/,
              );
              return message;
            },
          );

          const playground = new PlaygroundPage(page, project.id);

          await test.step(`Put {"${MISSPELT_KEY}": 40} in the Extra body parameters box`, async () => {
            await playground.goto();
            await playground.waitForReady();
            await playground.selectModelFromProvider(0, group, REGISTRY_MODEL.gemini2);
            await playground.fillUserMessage('Reply with the single word OK.');
            await playground.openModelParameters(0);
            await playground.setExtraBodyParameters(JSON.stringify(customParameters));
            await playground.closeModelParameters();
          });

          const status = await test.step('Run, and let the request reach the backend', async () => {
            // Not routed in the browser, unlike every other spec driving this
            // panel: the backend's answer IS the subject here. The waiter is
            // armed before the click because the POST is in flight the moment
            // Run is pressed.
            const response = page.waitForResponse(
              (r) => r.request().method() === 'POST' && isChatCompletion(r.url()),
              { timeout: 60_000 },
            );
            await playground.clickRun();
            return (await response).status();
          });

          await test.step('The streaming request itself succeeds — the refusal is in the stream', async () => {
            // The hop this spec exists for. A 400 here would mean the stream
            // was never opened, which the frontend reports as a transport
            // failure with none of the backend's words in it.
            expect(
              status,
              'the refusal must arrive as an SSE event on a 200, not as the response status',
            ).toBe(200);
          });

          await test.step('…and the Playground renders it verbatim', async () => {
            await playground.waitForPromptOutputErrors(1);

            // The whole tag text, matched exactly: a build that kept the
            // "Run failed" card but replaced the message with the generic line
            // is the regression, and a `toContainText` on the key alone would
            // also pass on a message that had lost the supported list.
            await expect(
              playground.promptOutputErrorTags(),
              'the failed run quotes the backend’s own refusal, unchanged',
            ).toHaveText([`Run failed: ${expectedMessage}`]);
            await expect(
              playground.promptOutputMarkdownBlocks(),
              'and a refused run renders no model answer beside it',
            ).toHaveCount(0);
          });

          await test.step('The whole message is readable on the tag’s tooltip', async () => {
            // The tag truncates to one line, and the actionable half of this
            // message — the list of settings the provider does take — is at the
            // END of it. Without the tooltip a user sees "Unsupported Gemini
            // setting in custom_parameters, key…" and nothing they can fix.
            expect(
              await playground.promptOutputErrorTooltipText(),
              'hovering the truncated tag gives the full refusal',
            ).toBe(expectedMessage);
          });
        },
      );
    },
  );
}
