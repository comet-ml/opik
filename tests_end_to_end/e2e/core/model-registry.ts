/**
 * Reading the deployment's own LLM model registry — `GET /v1/private/llm/models`.
 *
 * The frontend seeds `modelRegistryStore` from the in-tree `PROVIDER_MODELS`
 * constant and then OVERWRITES it with this endpoint's answer on mount, so this
 * is what the panel-gating utilities actually read at runtime. A spec whose
 * expected outcome depends on which models a provider lists — rather than on
 * the frontend logic alone — has to assert that precondition against this, not
 * against the constant.
 *
 * Fetch rather than the suite's SDK client for the same reason as
 * `core/provider-keys.ts`: the generated SDK has no surface for the registry.
 */
import { loadEnvConfig } from '../config/env.config';
import type { OpenRouterRegionName } from './provider-keys';

export interface RegistryModel {
  /** The id the frontend matches on, e.g. `gpt-5-nano` or `openai/gpt-5-nano`. */
  id: string;
  /**
   * The provider-qualified id, when the row carries one — `vertex_ai/gemini-2.5-flash`
   * for the Vertex AI copy of a model Gemini also serves bare.
   *
   * Absent on most rows, and that absence is load-bearing:
   * `transformFetched` builds every dropdown value as
   * `getRoutableProviderModelValue(provider, qualified_name || id)`, so this is
   * the field that makes the two providers' otherwise-identical rows resolve to
   * two different stored values behind one display label. A spec asserting that
   * a span logged under `google_ai` and one logged under `google_vertexai` land
   * on DIFFERENT providers has to be able to name the value it expects.
   */
  qualified_name?: string | null;
  /**
   * The row's display label — and the flag that decides whether any model
   * picker LISTS it.
   *
   * Optional and nullable, never defaulted: `scripts/sync_provider_models.py`'s
   * convention is that a dropdown-curated row carries a label and every other
   * row OMITS THE KEY ENTIRELY, which is how `/v1/private/llm/models` serves
   * the 420 unlabelled OpenRouter rows on staging for 2.2.132. So "no label" is
   * a fact about the picker rather than missing data, and a caller asking which
   * rows are offered has to read it through {@link listsInPicker} — the same
   * `Boolean(m.label)` the frontend's own `isDropdownVisible` computes — not by
   * comparing against `null` or `''`, either of which answers only one of the
   * two shapes the endpoint uses.
   */
  label?: string | null;
  /** The registry's own reasoning flag. NOT what gates an OpenRouter model. */
  reasoning: boolean;
  structured_output: boolean;
  /**
   * Which OpenRouter regions serve this model (opik#9882, OPIK-9028) — read
   * off `openrouter.ai`, `eu.openrouter.ai` and `us.openrouter.ai`'s public
   * model lists by `scripts/sync_provider_models.py --regions-only`.
   *
   * Only OpenRouter rows carry it at all; `openai`, `anthropic`, `gemini` and
   * `vertex-ai` rows have no `regions` key, which is what keeps a region from
   * ever filtering them.
   *
   * Optional for the same reason {@link label} is, and the two shapes mean
   * OPPOSITE things: `[]` is "served in no region", while an ABSENT key is
   * "nobody checked", which `getOpenRouterUnavailableReason` deliberately
   * treats as served everywhere. So a caller must not default this to `[]` —
   * read it through {@link servedInRegion}.
   */
  regions?: string[];
}

/** Every provider the registry answers for, each with its model list. */
export type RegistryModelsMap = Record<string, RegistryModel[]>;

export async function fetchRegistryModels(): Promise<RegistryModelsMap> {
  const env = loadEnvConfig();
  const response = await fetch(`${env.apiBaseUrl}/v1/private/llm/models`, {
    headers: {
      ...(env.apiKey ? { authorization: env.apiKey } : {}),
      ...(env.workspace ? { 'Comet-Workspace': env.workspace } : {}),
    },
  });
  if (!response.ok) {
    throw new Error(`GET /v1/private/llm/models returned ${response.status}`);
  }
  return (await response.json()) as RegistryModelsMap;
}

/** The model ids one provider lists, as a set for membership questions. */
export function registryModelIds(
  models: RegistryModelsMap,
  provider: string,
): ReadonlySet<string> {
  return new Set((models[provider] ?? []).map((model) => model.id));
}

/**
 * One provider's `reasoning` flag for a model id, or `undefined` when the
 * provider does not list it.
 *
 * Returned rather than defaulted to `false`: "the registry says this model is
 * not a reasoning model" and "the registry has never heard of this model" are
 * different facts, and a spec asserting the first must not be satisfied by the
 * second.
 */
export function registryReasoningFlag(
  models: RegistryModelsMap,
  provider: string,
  id: string,
): boolean | undefined {
  return (models[provider] ?? []).find((model) => model.id === id)?.reasoning;
}

/**
 * Whether a registry row is offered by the model pickers.
 *
 * This IS the frontend's rule, not a paraphrase of it:
 * `useLLMProviderModelsData` filters every dropdown with
 * `isDropdownVisible = Boolean(m.label)`. Mirrored here rather than asserted as
 * `label === null` because the endpoint expresses "no label" as an absent key,
 * so a spec comparing against one shape would silently stop discriminating if
 * the serializer started emitting the other.
 */
export function listsInPicker(model: RegistryModel): boolean {
  return Boolean(model.label);
}

/**
 * Whether a registry row is served in `region`, by the frontend's own rule.
 *
 * This IS `getOpenRouterUnavailableReason` (`lib/openRouterRegion.ts`), not a
 * paraphrase of it, and it has two branches a caller must not collapse:
 *
 *  - Only a REGIONAL region can refuse anything. `global` and `unknown` have no
 *    entry in `REGIONAL_OPENROUTER_REGIONS`, so no model is ever unserved there
 *    — which is why a global host's pickers list every labelled row including
 *    the ones whose `regions` is `[]`.
 *  - An ABSENT `regions` key is served everywhere. The sync omits the key for a
 *    model it never checked, and the PR's stated rule is that `undefined` must
 *    never read as not served; `[]`, by contrast, really does mean nowhere.
 *
 * Mirrored here rather than asserted against a hard-coded list of ids because
 * `scripts/sync_provider_models.py --regions-only` regenerates every `regions`
 * line on each release, so a spec naming models would be asserting the artifact.
 */
export function servedInRegion(model: RegistryModel, region: OpenRouterRegionName): boolean {
  if (region !== 'eu' && region !== 'us') return true;
  return model.regions === undefined || model.regions.includes(region);
}

/**
 * Two ids one provider serves, one the pickers LIST and one they omit.
 *
 * The pair, not either half alone, is what makes an assertion about a stored
 * unlisted id discriminating: the listed id proves the picker's option list and
 * its search really do offer this provider's models on this deployment, so
 * "the unlisted id is in no option list" is a verdict rather than a dead check
 * over a list that was empty all along.
 */
export interface RegistryListingPair {
  /** An id the provider serves and the pickers omit — it carries no label. */
  unlisted: string;
  /** An id the provider serves and the pickers offer. */
  listed: string;
  /**
   * The label the listed row carries, which is what a picker renders for it.
   * Returned rather than assumed equal to `listed`: it is only on OpenRouter
   * that the two coincide.
   */
  listedLabel: string;
}

/**
 * Ids excluded from the `unlisted` pick because they are unlisted for a reason
 * other than the label convention, and would make the pair prove the wrong
 * thing.
 *
 * `DECISION_MODELS` (`constants/decisionModels.ts`) are not in the registry at
 * all; `useLLMProviderModelsData` splices them into the RESOLUTION map only, so
 * a picker resolves them while never offering them. A `:batch` id is served
 * only through OpenRouter's batch API, and `NewRunSidebar` refuses to treat one
 * as runnable whatever its label says — so a rerun seeded on one would be
 * replaced for that reason and the spec would read as a regression.
 */
const NOT_UNLISTED_BY_LABEL = (id: string): boolean =>
  id.startsWith('~') || id.startsWith('typesafe/') || id.includes(':');

/**
 * Pick a listed/unlisted pair out of one provider's registry rows.
 *
 * Picked at RUNTIME and never pinned, because which ids carry a label is
 * regenerated by `scripts/sync_provider_models.py` on every provider-model sync
 * — opik#9277 alone moved eight of them — so a spec naming one would be
 * asserting the artifact and would go quietly vacuous the moment the sync
 * labelled it. Chosen as the lexicographically first of each kind so two runs
 * against one deployment agree, which is what makes a failure reproducible.
 *
 * Both halves are REQUIRED: this throws rather than returning a partial pair,
 * because a caller that fell back to a single id would be asserting without its
 * control.
 */
export function pickRegistryListingPair(
  models: RegistryModelsMap,
  provider: string,
): RegistryListingPair {
  const rows = models[provider];
  if (!Array.isArray(rows)) {
    throw new Error(
      `pickRegistryListingPair: the registry carries no '${provider}' provider ` +
        `(it has: ${Object.keys(models).join(', ') || 'nothing'})`,
    );
  }
  const byId = (a: RegistryModel, b: RegistryModel) => (a.id < b.id ? -1 : 1);
  const unlisted = rows
    .filter((row) => !listsInPicker(row) && !NOT_UNLISTED_BY_LABEL(row.id))
    .sort(byId)[0];
  const listed = rows.filter(listsInPicker).sort(byId)[0];
  if (!unlisted || !listed) {
    throw new Error(
      `pickRegistryListingPair: '${provider}' serves ${rows.length} models but ` +
        `${unlisted ? 'none without' : 'none with'} a label — no listed/unlisted ` +
        'pair to pick, so a spec about an unlisted id has no control',
    );
  }
  return { unlisted: unlisted.id, listed: listed.id, listedLabel: listed.label! };
}

/**
 * The value a picker STORES for a registry row, as the frontend composes it.
 *
 * This IS `transformFetched`'s rule, not a paraphrase:
 * `getRoutableProviderModelValue(provider, qualified_name || id)`, whose only
 * special case is Vertex AI — a value with no `/` in it gets a `vertex_ai/`
 * prefix, because `vertex-ai` and `gemini` serve overlapping model names and the
 * prefix is what keeps the two providers' rows from collapsing onto one stored
 * value.
 *
 * Mirrored here because on `vertex-ai` the stored value and the row's `id` are
 * DIFFERENT strings, and a spec about a stored id has to be able to name the one
 * the product would actually have written. {@link pickRegistryListingPair}
 * returns `id`, which is the right answer for every provider whose rows carry no
 * `qualified_name` and the wrong one for Vertex.
 */
export function registryStoredValue(provider: string, model: RegistryModel): string {
  const base = model.qualified_name || model.id;
  return provider === 'vertex-ai' && !base.includes('/') ? `vertex_ai/${base}` : base;
}

/**
 * One provider's listed/unlisted pair as the values a picker would STORE, with
 * the listed row's label beside it.
 *
 * The sibling of {@link pickRegistryListingPair} for the Vertex shape, and
 * separate from it on purpose: that one answers "which id does this provider
 * serve", which is what a spec seeding a span wants, and this one answers "what
 * would the picker have persisted", which is what a spec seeding a RULE wants.
 * Collapsing them would make every existing caller's `unlisted` silently change
 * meaning on the one provider where the two differ.
 *
 * `listedLabel` is returned because it is the discriminating half: a picker
 * showing a labelled row's LABEL rather than its stored value is what proves the
 * unlisted row's raw-value fallback actually ran, instead of the trigger merely
 * echoing whatever it was given.
 */
export interface RegistryStoredValuePair {
  /** The value a picker would store for a row it does NOT offer. */
  unlistedValue: string;
  /** The value a picker would store for a row it offers. */
  listedValue: string;
  /** The label a picker renders for the listed row. */
  listedLabel: string;
}

export function pickRegistryStoredValuePair(
  models: RegistryModelsMap,
  provider: string,
): RegistryStoredValuePair {
  const rows = models[provider];
  if (!Array.isArray(rows)) {
    throw new Error(
      `pickRegistryStoredValuePair: the registry carries no '${provider}' provider ` +
        `(it has: ${Object.keys(models).join(', ') || 'nothing'})`,
    );
  }
  const byId = (a: RegistryModel, b: RegistryModel) => (a.id < b.id ? -1 : 1);
  const unlisted = rows
    .filter((row) => !listsInPicker(row) && !NOT_UNLISTED_BY_LABEL(row.id))
    .sort(byId)[0];
  const listed = rows.filter(listsInPicker).sort(byId)[0];
  if (!unlisted || !listed) {
    throw new Error(
      `pickRegistryStoredValuePair: '${provider}' serves ${rows.length} models but ` +
        `${unlisted ? 'none without' : 'none with'} a label — no listed/unlisted ` +
        'pair to pick, so a spec about an unlisted stored value has no control',
    );
  }
  return {
    unlistedValue: registryStoredValue(provider, unlisted),
    listedValue: registryStoredValue(provider, listed),
    listedLabel: listed.label!,
  };
}
