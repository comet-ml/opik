/**
 * Module-level store bridging the React Query registry cache to pure utility
 * functions that can't call hooks (getProviderFromModel, isReasoningModel).
 *
 * Why this exists as a separate module:
 *
 * 1. Cycle-free. `hooks/useLLMProviderModelsData.ts` and `lib/provider.ts`
 *    both need to participate here; importing this module from both sides
 *    avoids the quiet circular import they would otherwise form.
 *
 * 2. Explicit ownership. The cells below are mutable module state — a
 *    necessary evil for the "pure util reads hook-derived data" bridge.
 *    Keeping them in a dedicated file makes the boundary obvious and
 *    testable, rather than hidden inside the hook implementation.
 *
 * 3. Seeded at init. The cells start populated from the static
 *    PROVIDER_MODELS and HIDDEN_PROVIDER_MODELS constants that this
 *    branch keeps in-tree (see useLLMProviderModelsData.ts, OPIK-5022
 *    will delete them). This
 *    eliminates the hydration-window class of bugs where a pre-fetch
 *    read would return the wrong provider for every persisted
 *    non-OpenAI model on every cold load.
 *
 *    The hook overwrites these cells on mount with the merged CDN data,
 *    so fresh-from-CDN models benefit from accurate flags as soon as the
 *    fetch resolves; known-since-release models work correctly from
 *    render 1.
 */

import {
  HIDDEN_PROVIDER_MODELS,
  PROVIDER_MODELS,
} from "@/constants/providerModels";
import { PROVIDER_TYPE, ProviderModelsMap } from "@/types/providers";
import { ModelParams, ModelParamsByProvider } from "@/types/modelParams";

export type ModelFlags = {
  reasoning: boolean;
  structuredOutput: boolean;
  supportedParameters?: string[];
  reasoningEfforts?: string[];
};

const buildInitialFlags = (): Map<string, ModelFlags> => {
  const index = new Map<string, ModelFlags>();
  for (const models of Object.values(PROVIDER_MODELS)) {
    for (const m of models) {
      // Real flags arrive from the backend on mount; OPENAI_MODEL_CAPABILITIES outranks them for OpenAI.
      index.set(m.value, { reasoning: false, structuredOutput: false });
    }
  }
  return index;
};

const buildInitialSnapshot = (): ProviderModelsMap => {
  const snapshot: ProviderModelsMap = { ...PROVIDER_MODELS };
  for (const [provider, models] of Object.entries(HIDDEN_PROVIDER_MODELS)) {
    snapshot[provider] = [
      ...(snapshot[provider] ?? []),
      ...models.map((model) => ({ value: model, label: model })),
    ];
  }
  return snapshot;
};

const INITIAL_SNAPSHOT: ProviderModelsMap = buildInitialSnapshot();
const INITIAL_FLAGS: Map<string, ModelFlags> = buildInitialFlags();

export type ModelParamsIndex = Map<string, Map<string, ModelParams>>;

let latestSnapshot: ProviderModelsMap = INITIAL_SNAPSHOT;
let latestFlags: Map<string, ModelFlags> = INITIAL_FLAGS;
let latestParams: ModelParamsIndex = new Map();
let latestProfiles: ModelParamsByProvider = {};
let paramsVersion = 0;
const paramsListeners = new Set<() => void>();

// The hook fills the params and profiles in an effect, after the render that received them, so a
// component reading them while rendering subscribes here to render again once they land.
export const subscribeToModelParams = (listener: () => void): (() => void) => {
  paramsListeners.add(listener);
  return () => {
    paramsListeners.delete(listener);
  };
};

export const getModelParamsVersion = (): number => paramsVersion;

const notifyModelParamsChanged = (): void => {
  paramsVersion += 1;
  paramsListeners.forEach((listener) => listener());
};

export const getLatestProviderModelsSnapshot = (): ProviderModelsMap =>
  latestSnapshot;

export const getLatestModelFlags = (
  model?: string | null,
): ModelFlags | undefined => {
  if (!model) return undefined;
  return latestFlags.get(model);
};

export const getLatestListedModelParams = (
  provider: string,
  model?: string | null,
): ModelParams | undefined => {
  if (!model) return undefined;
  return latestParams.get(provider)?.get(model);
};

export const hasLatestModelList = (provider: string): boolean =>
  latestParams.has(provider);

export const getLatestProviderProfile = (
  provider: string,
): ModelParams | undefined => latestProfiles[provider];

export const setLatestModelParams = (index: ModelParamsIndex): void => {
  latestParams = index;
  notifyModelParamsChanged();
};

export const setLatestProviderProfiles = (
  profiles: ModelParamsByProvider,
): void => {
  latestProfiles = profiles;
  notifyModelParamsChanged();
};

export const setLatestProviderModelsSnapshot = (
  snapshot: ProviderModelsMap,
): void => {
  latestSnapshot = snapshot;
};

export const setLatestModelFlags = (flags: Map<string, ModelFlags>): void => {
  latestFlags = flags;
};

/**
 * Reset the store to its initial (static-constant-seeded) state.
 * Intended for test suites that want a clean slate between cases.
 */
export const resetModelRegistryStoreForTesting = (): void => {
  latestSnapshot = INITIAL_SNAPSHOT;
  latestFlags = INITIAL_FLAGS;
  latestParams = new Map();
  latestProfiles = {};
  notifyModelParamsChanged();
};

/**
 * Known FE provider keys. Used by `getProviderFromModel` to guard against
 * YAML-backed snapshot keys we don't recognize (future provider shipped via
 * CDN before matching FE metadata).
 */
export const KNOWN_PROVIDER_TYPES: ReadonlySet<string> = new Set(
  Object.values(PROVIDER_TYPE),
);
