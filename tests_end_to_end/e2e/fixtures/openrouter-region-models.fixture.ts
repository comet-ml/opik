import type { Page } from '@playwright/test';
import { test as baseTest, expect } from './otel-structured-attribute-spans.fixture';
import { registerUnbilledModel } from '../core/llm-model-policy';
import { openRouterRegion, type OpenRouterRegionName } from '../core/provider-keys';
import {
  fetchRegistryModels,
  listsInPicker,
  servedInRegion,
  type RegistryModelsMap,
} from '../core/model-registry';

/** The one provider whose registry rows carry `regions`, so the only one a region filters. */
export const OPEN_ROUTER_REGION_PROVIDER = 'openrouter';

/**
 * The regional region the stubbed arms pin.
 *
 * `eu` rather than `us` because the two are handled by one pure helper —
 * `REGIONAL_OPENROUTER_REGIONS` has an identical entry for each and
 * `getOpenRouterUnavailableReason` branches on neither — so driving both would
 * buy a second render of the same code path. The short name is derived from
 * this constant rather than spelled next to it, so flipping it here moves every
 * expectation with it.
 */
export const REGIONAL_REGION: OpenRouterRegionName = 'eu';

/**
 * The short names `REGIONAL_OPENROUTER_REGIONS` (`lib/openRouterRegion.ts`)
 * gives the two regions that can be named, and the deliberate gap at `global`
 * and `unknown`: neither has an entry, so `getOpenRouterRegionShortName`
 * answers undefined and `getProviderTypeLabel` returns the plain label. A
 * missing entry here therefore means "no suffix", not "unknown suffix".
 */
const REGION_SHORT_NAMES: Partial<Record<OpenRouterRegionName, string>> = {
  eu: 'EU',
  us: 'US',
};

/**
 * The short name the product uses for `region` wherever it names one — the
 * picker's group suffix and the unavailable-model reason both read it — or
 * `undefined` for a region that names nothing.
 */
export function openRouterRegionShortName(region: OpenRouterRegionName): string | undefined {
  return REGION_SHORT_NAMES[region];
}

/**
 * The group label every model picker gives OpenRouter in `region` —
 * `getProviderTypeLabel`'s answer, which is also what the AI-providers table
 * and the provider grid render.
 */
export function openRouterGroupLabel(region: OpenRouterRegionName): string {
  const short = openRouterRegionShortName(region);
  return short ? `OpenRouter (${short})` : 'OpenRouter';
}

/**
 * The line a model picker shows against a model `region` does not serve —
 * `getRegionalUnavailableReason`'s wording.
 *
 * Throws rather than returning undefined for a region that cannot refuse
 * anything: a caller asking for this wording about `global` has a bug in its
 * premise, and a defaulted empty string would be compared against an element
 * the product correctly never mounted.
 */
export function openRouterUnavailableReason(region: OpenRouterRegionName): string {
  const short = openRouterRegionShortName(region);
  if (!short) {
    throw new Error(
      `openRouterUnavailableReason: region '${region}' refuses no model, so it has no reason ` +
        'wording — only eu and us do',
    );
  }
  return `Not available in OpenRouter's ${short} region`;
}

/**
 * The region query every reader goes through —
 * `GET /v1/private/llm-provider-key/openrouter/region`, cached under
 * `OPENROUTER_REGION_KEY` for five minutes.
 *
 * Scoped to the `openrouter/region` sub-path, never `**\/llm-provider-key*`:
 * the picker's own `useProviderKeys` list request shares that prefix, and
 * answering it from a stub is exactly what the `openRouterProvider` fixture's
 * header warns leaves `useModelSelection` on an empty provider config.
 */
const REGION_ENDPOINT_GLOB = '**/v1/private/llm-provider-key/openrouter/region';

export interface OpenRouterRegionModelsRef {
  /**
   * The region this deployment reports for itself, read from the endpoint
   * before any browser opened — `global` on a default OSS install, `eu` or
   * `us` on a regional one.
   */
  deploymentRegion: OpenRouterRegionName;
  /** The whole registry answer, for a spec that wants to assert more of it. */
  registry: RegistryModelsMap;
  /**
   * Every labelled OpenRouter model, sorted — what a picker must offer on a
   * `global` or `unknown` host, where nothing is ever filtered.
   */
  allLabels: string[];
  /** The labelled models `region` serves, sorted — what its pickers must offer. */
  servedLabels(region: OpenRouterRegionName): string[];
  /** The labelled models `region` does NOT serve, sorted. */
  unservedLabels(region: OpenRouterRegionName): string[];
  /**
   * One labelled model {@link REGIONAL_REGION} does not serve, picked
   * deterministically — for the spec that persists a card on it and then moves
   * the host out from under it.
   */
  unservedModel: string;
  /**
   * Make the browser read `region` for the rest of the test, from the next
   * navigation on.
   *
   * Call it BEFORE `goto`/`reload`: the query holds its answer for five
   * minutes, so a stub installed on a live page is not read again until the app
   * remounts.
   */
  serveRegion(region: OpenRouterRegionName): Promise<void>;
}

export interface OpenRouterRegionModelsFixtures {
  openRouterRegionModels: OpenRouterRegionModelsRef;
}

/**
 * What this deployment's registry says about where each OpenRouter model is
 * served, plus the ability to show the browser a chosen region (opik#9882,
 * OPIK-9028).
 *
 * ## Why the region is STUBBED rather than moved
 *
 * The region follows the workspace's single OpenRouter `base_url`, falling back
 * to the server's own `openRouterUrl`. That row is workspace-global and the
 * suite runs `fullyParallel`, so a spec that moved it to force a region would
 * change the answer for every spec running beside it — including
 * `online-evaluation-jev-decision-model.spec.ts`, which creates an ENABLED Jev
 * rule a regional region refuses with a 400. `provider-openrouter-region.spec.ts`
 * and `online-evaluation-jev-region-availability.spec.ts` both say so in their
 * own headers and both stay read-only for it; this fixture does not reopen that
 * decision.
 *
 * Answering the region QUERY in the browser is the one lever that leaves the
 * workspace alone. It is also enough, because the filter is entirely
 * client-side: `useLLMProviderModelsData` reads `regions` off
 * `GET /v1/private/llm/models` — the real, unstubbed answer, regenerated by
 * `scripts/sync_provider_models.py` every release — and drops a row when
 * `getOpenRouterUnavailableReason` says the region does not serve it. So the
 * data under test is the server's and only the region is the test's.
 *
 * What the stub cannot say anything about is the server RESOLVING a region from
 * a host, which is why the deployment's own answer is read too and
 * `provider-openrouter-region.spec.ts` covers the resolution itself.
 *
 * `unavailable_decision_models` is stubbed EMPTY on every leg. That is the
 * honest shape for these specs — they read the OpenRouter chat group and a chat
 * model's own reason, never Jev — and it keeps the Jev refusal, whose two
 * wordings depend on the server's separately-pinned Decisions URL, out of
 * assertions that are not about it. `online-evaluation-jev-region-availability`
 * owns that behaviour and reads the endpoint for real.
 *
 * ## Why nothing is torn down
 *
 * It creates nothing. The `page.route` handler dies with the page's context,
 * and the OpenRouter key it needs is ensured by `openRouterProvider`, which is
 * strictly additive for the reason that fixture documents.
 *
 * ## Why the unserved model is registered unbilled
 *
 * `unservedModel` is whatever the catalog offers first among the rows the region
 * refuses, so it can be any model at any price — `llm-model-policy` would refuse
 * some of them by name. Safe on the same basis as `unlistedRegistryModel`: every
 * spec taking this fixture reads a picker, a trigger or a stored blob, and none
 * of them ever presses Run, so no completion is built for the id and none
 * reaches OpenRouter. Anyone extending a spec here to run something must pick
 * its model from the allowlist instead.
 */
export const test = baseTest.extend<OpenRouterRegionModelsFixtures>({
  openRouterRegionModels: async ({ page, openRouterProvider }, use) => {
    expect(
      openRouterProvider.configured,
      'the workspace has an OpenRouter key, or the pickers mount no OpenRouter group ' +
        'at all and every "this model is not offered" assertion would pass vacuously',
    ).toBe(true);

    const registry = await fetchRegistryModels();
    const rows = registry[OPEN_ROUTER_REGION_PROVIDER];
    expect(
      Array.isArray(rows),
      `the registry answers for '${OPEN_ROUTER_REGION_PROVIDER}' (it has: ` +
        `${Object.keys(registry).join(', ') || 'nothing'})`,
    ).toBe(true);

    const labelled = rows!.filter(listsInPicker);
    const labelsIn = (region: OpenRouterRegionName): string[] =>
      labelled
        .filter((row) => servedInRegion(row, region))
        .map((row) => row.label!)
        .sort();
    const labelsNotIn = (region: OpenRouterRegionName): string[] =>
      labelled
        .filter((row) => !servedInRegion(row, region))
        .map((row) => row.label!)
        .sort();

    const served = labelsIn(REGIONAL_REGION);
    const unserved = labelsNotIn(REGIONAL_REGION);

    // The premise, as a server-side fact, before any browser opens — both
    // halves separately, because they break in opposite directions a single
    // combined assertion could not name. A registry that served every labelled
    // row in `eu` leaves the filter with nothing to drop, so a picker that had
    // stopped filtering would still match; one that served none leaves the
    // group empty, so the picker would not render it and every assertion about
    // its contents would be about a group that is not there.
    expect(
      served.length,
      `the registry must serve at least one labelled OpenRouter model in '${REGIONAL_REGION}', ` +
        'or the region leaves nothing for a picker to offer',
    ).toBeGreaterThan(0);
    expect(
      unserved.length,
      `the registry must refuse at least one labelled OpenRouter model in '${REGIONAL_REGION}', ` +
        'or the filter has nothing to drop and a picker that ignored it would still pass',
    ).toBeGreaterThan(0);

    // Lexicographically first, so two runs against one deployment agree and a
    // failure is reproducible — the same reason `pickRegistryListingPair`
    // orders its pick. A `:` id is served only through OpenRouter's batch API
    // and is refused as unrunnable whatever its regions say, so it would make
    // the pick prove the wrong thing.
    const unservedModel = unserved.find((label) => !label.includes(':'));
    expect(
      unservedModel,
      `every labelled OpenRouter model '${REGIONAL_REGION}' refuses is a batch (':') id, ` +
        'which is unselectable for an unrelated reason',
    ).toBeDefined();
    registerUnbilledModel(unservedModel!);

    const deploymentRegion = (await openRouterRegion()).region;

    await use({
      deploymentRegion,
      registry,
      allLabels: labelled.map((row) => row.label!).sort(),
      servedLabels: labelsIn,
      unservedLabels: labelsNotIn,
      unservedModel: unservedModel!,
      serveRegion: (region) => serveRegion(page, region),
    });
  },
});

async function serveRegion(page: Page, region: OpenRouterRegionName): Promise<void> {
  // Unrouted first so a second call REPLACES the first rather than layering
  // over it: Playwright matches handlers newest-first, so a stale one would
  // keep answering as soon as the newer handler was ever removed.
  await page.unroute(REGION_ENDPOINT_GLOB);
  await page.route(REGION_ENDPOINT_GLOB, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ region, unavailable_decision_models: [] }),
    }),
  );
}

export { expect };
