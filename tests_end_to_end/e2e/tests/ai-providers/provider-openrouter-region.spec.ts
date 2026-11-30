import type { Locator } from '@playwright/test';
import { test, expect } from '@e2e/fixtures';
import { ConfigurationPage } from '@e2e/pom/configuration.page';
import { openRouterRegion, type OpenRouterRegionName } from '@e2e/core/provider-keys';

/**
 * The label `OPENROUTER_REGION_NAMES` gives each region, and the deliberate gap
 * at `unknown`: the map has no entry for it, so `getOpenRouterRegionName`
 * returns undefined and `OpenRouterRegionHint` renders nothing at all. Both
 * `openRouterRegion.test.ts` and `OpenRouterRegionHint.test.tsx` pin that, so
 * `null` here means "no line", not "label unknown".
 */
const REGION_LABELS: Record<OpenRouterRegionName, string | null> = {
  global: 'Global',
  eu: 'European Union',
  us: 'United States',
  unknown: null,
};

/**
 * The AI-provider form names the OpenRouter region the workspace's requests go
 * to, and no other provider's form claims one (opik#9857, OPIK-9028).
 *
 * `GET /v1/private/llm-provider-key/openrouter/region` resolves the region from
 * the host of the workspace's OpenRouter `base_url`, falling back to the
 * server's own `openRouterUrl`. The dialog's line is read straight off that
 * answer, so this spec reads the endpoint first and asserts the UI against it
 * rather than against a hard-coded region: a default OSS install answers
 * `global`, a regional deployment answers `eu` or `us`, and both are correct
 * answers the same spec has to hold for.
 *
 * Why the line matters enough for a permanent test: an OpenRouter key is
 * workspace-wide and its host decides where every prompt, judge call and trace
 * payload is sent. A dialog that silently showed the wrong region — or showed
 * one where the server does not recognise the host at all — would tell an
 * administrator their traffic stays in the EU when it does not, which is a
 * compliance answer rather than a cosmetic one. The OpenAI arm is the control
 * that keeps an empty render from reading as a pass: `OpenRouterRegionHint` is
 * mounted only for OpenRouter, so "no line" has to be true THERE and false
 * here.
 *
 * READ-ONLY by construction, and that is load-bearing rather than tidiness.
 * The region follows the workspace's single OpenRouter key, so a spec that
 * moved its `base_url` to force a region would change the answer for every
 * parallel spec that needs Jev served — `online-evaluation-jev-decision-model`
 * creates an ENABLED Jev rule, which a regional region refuses outright with a
 * 400. Nothing here submits either dialog.
 *
 * The `openRouterProvider` fixture supplies the precondition for the second
 * arm (a row to open the Edit dialog on) and is strictly additive: it reuses
 * whatever key the workspace has and adds a key with NO `base_url` when there
 * is none, which leaves the region exactly where it was — the server's own URL.
 */
test.describe('AI Providers — OpenRouter region', { tag: ['@area:configuration'] }, () => {
  test(
    "the OpenRouter form names the workspace's region, and OpenAI's names none",
    { tag: ['@t2-cuj', '@cap:configuration.ai-provider-openrouter-region'] },
    async ({ page, openRouterProvider }) => {
      const cfg = new ConfigurationPage(page);

      const expectedLabel = await test.step('Read the region the server reports', async () => {
        const info = await openRouterRegion();
        // Asserted against the enum rather than defaulted: a region value this
        // suite does not know would otherwise fall through to "no line
        // expected" and pass while the dialog showed something else entirely.
        expect(
          Object.keys(REGION_LABELS),
          `the endpoint reported region '${info.region}', which is not an OpenRouterRegion`,
        ).toContain(info.region);
        return REGION_LABELS[info.region];
      });

      await test.step('The workspace has an OpenRouter key', async () => {
        expect(
          openRouterProvider.configured,
          'the Edit arm below needs an OpenRouter row to open',
        ).toBe(true);
      });

      await test.step('The OpenRouter form shows exactly that region', async () => {
        await cfg.gotoAiProviders();
        const dialog = await cfg.openProviderDialog();
        await cfg.chooseProviderInDialog(dialog, 'OpenRouter');
        // The form rendered at all, asserted before anything about the region
        // line: a "no line" assertion over a dialog still resolving its queries
        // is a test that cannot fail.
        await expect(
          dialog.getByRole('textbox', { name: 'OpenRouter API Key' }),
          'the OpenRouter configuration form is on screen',
        ).toBeVisible();
        await expectRegionLine(cfg, dialog, expectedLabel);
      });

      await test.step('The OpenAI form shows no region at all', async () => {
        const dialog = page.getByTestId('add-provider-dialog');
        await cfg.backToProviderGrid(dialog);
        await cfg.chooseProviderInDialog(dialog, 'OpenAI');
        await expect(
          dialog.getByRole('textbox', { name: 'OpenAI API Key' }),
          'the OpenAI configuration form is on screen',
        ).toBeVisible();
        await expect(
          cfg.openRouterRegionHint(dialog),
          'the region hint is mounted for OpenRouter only',
        ).toHaveCount(0);
        // Not just the testid: a region line added to the shared cloud-provider
        // form under a different element would be the same defect.
        await expect(
          dialog.getByText(/Region:/),
          'the OpenAI form names no region in any element',
        ).toHaveCount(0);
        await cfg.closeProviderDialog(dialog);
      });

      await test.step("The stored row's Edit dialog shows the same region", async () => {
        // The second surface the hint is mounted on, and the one an
        // administrator reaches when checking an existing key rather than
        // adding one. Nothing is saved.
        const dialog = await cfg.openBuiltInProviderEdit('OpenRouter');
        await expect(
          dialog.getByRole('textbox', { name: 'OpenRouter API Key' }),
          'the OpenRouter edit form is on screen',
        ).toBeVisible();
        await expectRegionLine(cfg, dialog, expectedLabel);
        await cfg.closeProviderDialog(dialog);
      });
    },
  );
});

/**
 * Assert the region line against the label the endpoint's region maps to.
 *
 * The branch is on the DEPLOYMENT's region — read and validated before the
 * browser opened — not on what the dialog rendered, so neither arm can be
 * satisfied by the other's state: a recognised region must produce exactly
 * `Region: <label>`, and an unrecognised host must produce no line at all.
 */
async function expectRegionLine(
  cfg: ConfigurationPage,
  dialog: Locator,
  expectedLabel: string | null,
): Promise<void> {
  const hint = cfg.openRouterRegionHint(dialog);
  if (expectedLabel === null) {
    await expect(
      hint,
      "an OpenRouter host the server does not recognise gets no region line (OPENROUTER_REGION_NAMES has no 'unknown' entry)",
    ).toHaveCount(0);
    return;
  }
  await expect(hint, 'the region line the endpoint implies').toHaveText(
    `Region: ${expectedLabel}`,
  );
}
