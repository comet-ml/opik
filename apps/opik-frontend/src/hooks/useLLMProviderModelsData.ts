import { useCallback, useEffect, useMemo } from "react";
import first from "lodash/first";
import isEmpty from "lodash/isEmpty";
import some from "lodash/some";
import {
  COMPOSED_PROVIDER_TYPE,
  OpenRouterRegion,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
  ProviderModelsMap,
} from "@/types/providers";
import useAppStore from "@/store/AppStore";
import useOpenAICompatibleModels from "@/hooks/useOpenAICompatibleModels";
import useLlmModels, { LlmModelsByProvider } from "@/api/llm/useLlmModels";
import useLlmModelProfiles from "@/api/llm/useLlmModelProfiles";
import useOpenRouterRegion from "@/api/provider-keys/useOpenRouterRegion";
import { ModelParams } from "@/types/modelParams";
import { parseComposedProviderType } from "@/lib/provider";
import { PROVIDERS } from "@/constants/providers";
import {
  getLatestProviderModelsSnapshot,
  KNOWN_PROVIDER_TYPES,
  ModelFlags,
  ModelParamsIndex,
  setLatestModelFlags,
  setLatestModelParams,
  setLatestProviderModelsSnapshot,
  setLatestProviderProfiles,
} from "@/lib/modelRegistryStore";
import { getRoutableProviderModelValue } from "@/lib/modelUtils";
import { DECISION_MODELS } from "@/constants/decisionModels";
import {
  getDecisionModelUnavailableReason,
  getOpenRouterUnavailableReason,
  isRegionalOpenRouterRegion,
} from "@/lib/openRouterRegion";

export type ProviderResolver = (
  modelName?: PROVIDER_MODEL_TYPE | "",
  preferredProvider?: COMPOSED_PROVIDER_TYPE | "",
) => COMPOSED_PROVIDER_TYPE | "";

export type ModelResolver = (
  lastPickedModel: PROVIDER_MODEL_TYPE | "",
  setupProviders: COMPOSED_PROVIDER_TYPE[],
  preferredProvider?: COMPOSED_PROVIDER_TYPE | "",
) => PROVIDER_MODEL_TYPE | "";

export type DropdownModelCheck = (
  modelName: PROVIDER_MODEL_TYPE | "",
  provider: COMPOSED_PROVIDER_TYPE | "",
) => boolean;

export type ModelUnavailableReasonCheck = (
  modelName: PROVIDER_MODEL_TYPE | "",
  provider?: COMPOSED_PROVIDER_TYPE | "",
) => string | undefined;

// Re-exported for backwards compatibility with callers that still import
// PROVIDER_MODELS from this module. Actual location is
// src/constants/providerModels.ts; moved there to break the hook ↔ store
// circular import (modelRegistryStore seeds its snapshot from it).
export { PROVIDER_MODELS } from "@/constants/providerModels";

// Re-exported for backwards compat. Actual store is in
// src/lib/modelRegistryStore.ts so the hook file stays focused and the
// circular import with lib/provider.ts is broken.
export {
  getLatestProviderModelsSnapshot,
  getLatestModelFlags,
} from "@/lib/modelRegistryStore";

// The region changes only when an admin changes the server's OpenRouter URL or a key's base_url.
const REGION_STALE_TIME = 5 * 60 * 1000;

const MINIMAL_FALLBACK: ProviderModelsMap = {
  [PROVIDER_TYPE.OPIK_FREE]: [
    {
      value: PROVIDER_MODEL_TYPE.OPIK_FREE_MODEL,
      label: "Free model",
    },
  ],
  [PROVIDER_TYPE.OPEN_AI]: [],
  [PROVIDER_TYPE.ANTHROPIC]: [],
  [PROVIDER_TYPE.OPEN_ROUTER]: [],
  [PROVIDER_TYPE.GEMINI]: [],
  [PROVIDER_TYPE.VERTEX_AI]: [],
  [PROVIDER_TYPE.CUSTOM]: [],
  [PROVIDER_TYPE.OLLAMA]: [],
  [PROVIDER_TYPE.BEDROCK]: [],
};

// Convention enforced by scripts/sync_provider_models.py:
// dropdown-curated models carry a `label`, everything else doesn't.
const isDropdownVisible = (m: LlmModelsByProvider[string][number]): boolean =>
  Boolean(m.label);

const isServedInRegion = (
  provider: string,
  m: LlmModelsByProvider[string][number],
  openRouterRegion?: OpenRouterRegion,
): boolean =>
  provider !== PROVIDER_TYPE.OPEN_ROUTER ||
  !getOpenRouterUnavailableReason(m.regions, openRouterRegion);

const transformFetched = (
  fetched: LlmModelsByProvider,
  {
    onlyVisible,
    openRouterRegion,
  }: { onlyVisible: boolean; openRouterRegion?: OpenRouterRegion },
): ProviderModelsMap => {
  const out: ProviderModelsMap = {};
  for (const [provider, models] of Object.entries(fetched)) {
    const filtered = onlyVisible
      ? models.filter(
          (m) =>
            isDropdownVisible(m) &&
            isServedInRegion(provider, m, openRouterRegion),
        )
      : models;
    out[provider] = filtered.map((m) => ({
      value: getRoutableProviderModelValue(
        provider as COMPOSED_PROVIDER_TYPE,
        m.qualified_name || m.id,
      ),
      label: m.label ?? m.id,
    }));
  }
  return out;
};

// Decisions models (Jev) aren't in the registry, but persisted rules on them must still resolve to
// OpenRouter. Added to the resolution map only: the dropdowns never list them unless a caller opts in.
const withDecisionModels = (models: ProviderModelsMap): ProviderModelsMap => {
  const openRouterModels = models[PROVIDER_TYPE.OPEN_ROUTER] ?? [];
  const missing = DECISION_MODELS.filter(
    (dm) => !openRouterModels.some((m) => m.value === dm.value),
  );
  return missing.length
    ? {
        ...models,
        [PROVIDER_TYPE.OPEN_ROUTER]: [...openRouterModels, ...missing],
      }
    : models;
};

export const buildFlagsIndex = (
  fetched: LlmModelsByProvider,
): Map<string, ModelFlags> => {
  const index = new Map<string, ModelFlags>();
  for (const [provider, models] of Object.entries(fetched)) {
    if (!KNOWN_PROVIDER_TYPES.has(provider)) {
      continue;
    }
    for (const m of models) {
      const flags: ModelFlags = {
        reasoning: m.reasoning,
        structuredOutput: m.structured_output,
        supportedParameters: m.supported_parameters,
        reasoningEfforts: m.reasoning_efforts,
      };
      index.set(
        getRoutableProviderModelValue(
          provider as COMPOSED_PROVIDER_TYPE,
          m.qualified_name || m.id,
        ),
        flags,
      );
      // A Vertex AI entry shares its bare id with the Gemini entry of the same name, and the
      // backend's provider order changes between restarts. The bare id only fills a gap (old
      // prompts saved a bare Vertex AI id), so it never replaces another entry's own value.
      if (!index.has(m.id)) {
        index.set(m.id, flags);
      }
    }
  }
  return index;
};

export const buildOpenRouterRegionsIndex = (
  fetched: LlmModelsByProvider,
): Map<string, string[]> => {
  const index = new Map<string, string[]>();
  for (const m of fetched[PROVIDER_TYPE.OPEN_ROUTER] ?? []) {
    if (m.regions) {
      index.set(m.id, m.regions);
    }
  }
  return index;
};

export const buildParamsIndex = (
  fetched: LlmModelsByProvider,
): ModelParamsIndex => {
  const index: ModelParamsIndex = new Map();
  for (const [provider, models] of Object.entries(fetched)) {
    if (!KNOWN_PROVIDER_TYPES.has(provider)) {
      continue;
    }
    const byModel = new Map<string, ModelParams>();
    for (const m of models) {
      if (!m.params) {
        continue;
      }
      byModel.set(
        getRoutableProviderModelValue(
          provider as COMPOSED_PROVIDER_TYPE,
          m.qualified_name || m.id,
        ),
        m.params,
      );
      if (!byModel.has(m.id)) {
        byModel.set(m.id, m.params);
      }
    }
    index.set(provider, byModel);
  }
  return index;
};

const useLLMProviderModelsData = () => {
  const {
    data: fetched,
    isPending,
    isFetched,
    isError,
    error,
  } = useLlmModels();
  const { data: profiles } = useLlmModelProfiles();
  const openAICompatibleModels = useOpenAICompatibleModels();
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data: openRouterRegionInfo, isFetched: isRegionFetched } =
    useOpenRouterRegion({ workspaceName }, { staleTime: REGION_STALE_TIME });
  const openRouterRegion = openRouterRegionInfo?.region;
  const unavailableDecisionModels =
    openRouterRegionInfo?.unavailable_decision_models;

  // Dropdown-facing map: only entries that are flagged as visible (i.e.
  // carry a label) appear here. Stable reference across renders.
  const providerModels = useMemo<ProviderModelsMap>(() => {
    const fromApi = fetched
      ? transformFetched(fetched, { onlyVisible: true, openRouterRegion })
      : {};
    return {
      ...MINIMAL_FALLBACK,
      ...fromApi,
      ...openAICompatibleModels,
    } as ProviderModelsMap;
  }, [fetched, openAICompatibleModels, openRouterRegion]);

  const openRouterRegions = useMemo(
    () =>
      fetched
        ? buildOpenRouterRegionsIndex(fetched)
        : new Map<string, string[]>(),
    [fetched],
  );

  // Full registry map (labelled + non-labelled entries) used only for
  // provider resolution, not for dropdowns. Needed because persisted
  // prompts can carry a non-curated model id (dated snapshot, removed
  // model, etc.) and `calculateModelProvider` must still resolve it.
  const fullProviderModels = useMemo<ProviderModelsMap>(() => {
    const fromApi = fetched
      ? transformFetched(fetched, { onlyVisible: false })
      : {};
    return withDecisionModels({
      ...MINIMAL_FALLBACK,
      ...fromApi,
      ...openAICompatibleModels,
    } as ProviderModelsMap);
  }, [fetched, openAICompatibleModels]);

  // Compat wrapper for callers that still expect a factory. Returns the
  // memoized map, so invoking this produces a stable reference too.
  const getProviderModels = useCallback(
    (): ProviderModelsMap => providerModels,
    [providerModels],
  );

  // Keep the module-level store in sync with the latest data so pure
  // utilities (getProviderFromModel, isReasoningModel) read current
  // values. Two subtleties:
  //
  // 1. The store receives the FULL registry (including non-dropdown
  //    entries like dated snapshots) because `getProviderFromModel` must
  //    resolve every routable model, not just the curated ones.
  //
  // 2. Before `fetched` resolves, we merge onto the existing seeded
  //    snapshot from the store instead of replacing it — otherwise the
  //    first render would clobber the PROVIDER_MODELS-seeded catalog
  //    with an empty map (MINIMAL_FALLBACK + openAICompatibleModels) and
  //    `getProviderFromModel` would fall through to OPEN_AI for every
  //    persisted non-OpenAI model during the hydration window. Once
  //    `fetched` is defined we overwrite the seeded entries with the
  //    CDN-fresh registry, and per-workspace openAICompatibleModels is
  //    always layered on top.
  useEffect(() => {
    const base = fetched
      ? {
          ...MINIMAL_FALLBACK,
          ...transformFetched(fetched, { onlyVisible: false }),
        }
      : getLatestProviderModelsSnapshot();
    setLatestProviderModelsSnapshot(
      withDecisionModels({
        ...base,
        ...openAICompatibleModels,
      }),
    );
    if (fetched) {
      setLatestModelFlags(buildFlagsIndex(fetched));
      setLatestModelParams(buildParamsIndex(fetched));
    }
  }, [fetched, openAICompatibleModels]);

  useEffect(() => {
    if (profiles) {
      setLatestProviderProfiles(profiles);
    }
  }, [profiles]);

  const calculateModelProvider: ProviderResolver = useCallback(
    (modelName, preferredProvider) => {
      if (!modelName) {
        return "";
      }

      // Resolve against the full registry (not just the dropdown-visible
      // subset) so persisted selections pointing at non-curated models —
      // dated snapshots, historically-selectable entries that were later
      // dropped from the dropdown — still return the correct provider.
      //
      // Two-pass match order:
      //  1. Exact value match across ALL providers first. This is the
      //     unambiguous case; a stored `vertex_ai/gemini-2.5-pro` matches
      //     only Vertex AI, never the Gemini direct entry.
      //  2. Bare-id suffix match as a fallback, for persisted bare ids
      //     like `gemini-2.5-pro` that originally selected a qualified-name
      //     entry. When a bare id exists in multiple providers, preference
      //     goes to the Gemini-direct entry (ordered ahead of Vertex AI in
      //     the snapshot) since that matches the older selection path.
      //
      // Provider-key guard: only accept keys whose parsed base type is in
      // KNOWN_PROVIDER_TYPES. Composed keys like `custom-llm:acme` are
      // fine because parseComposedProviderType extracts the prefix.
      const isKnownProvider = (providerName: string): boolean => {
        const baseType = parseComposedProviderType(
          providerName as COMPOSED_PROVIDER_TYPE,
        );
        return KNOWN_PROVIDER_TYPES.has(baseType);
      };

      const entries = Object.entries(fullProviderModels);

      if (preferredProvider && isKnownProvider(preferredProvider)) {
        const normalizedModel = getRoutableProviderModelValue(
          preferredProvider,
          modelName,
        );
        const preferredModels = fullProviderModels[preferredProvider] ?? [];
        if (
          preferredModels.some(
            (pm) => pm.value === normalizedModel || pm.value === modelName,
          )
        ) {
          return preferredProvider;
        }
      }

      // Pass 1: exact value match.
      const exact = entries.find(
        ([providerName, models]) =>
          isKnownProvider(providerName) &&
          models.some((pm) => modelName === pm.value),
      );
      if (exact) {
        return exact[0] as COMPOSED_PROVIDER_TYPE;
      }

      // Pass 2: bare-id suffix match against qualified-name values.
      const suffix = entries.find(
        ([providerName, models]) =>
          isKnownProvider(providerName) &&
          models.some(
            (pm) =>
              typeof pm.value === "string" &&
              pm.value.includes("/") &&
              modelName === pm.value.split("/").pop(),
          ),
      );
      return (suffix?.[0] as COMPOSED_PROVIDER_TYPE) ?? "";
    },
    [fullProviderModels],
  );

  const isDropdownModel: DropdownModelCheck = useCallback(
    (modelName, provider) => {
      if (!modelName || !provider) return false;
      const routableModel = getRoutableProviderModelValue(provider, modelName);
      return (providerModels[provider] ?? []).some(
        (pm) => pm.value === routableModel,
      );
    },
    [providerModels],
  );

  const getModelUnavailableReason: ModelUnavailableReasonCheck = useCallback(
    (modelName, provider) => {
      if (
        !modelName ||
        (!isRegionalOpenRouterRegion(openRouterRegion) &&
          !unavailableDecisionModels?.length)
      ) {
        return undefined;
      }
      const modelProvider = provider || calculateModelProvider(modelName);
      if (
        !modelProvider ||
        parseComposedProviderType(modelProvider) !== PROVIDER_TYPE.OPEN_ROUTER
      ) {
        return undefined;
      }
      return (
        getDecisionModelUnavailableReason(modelName, openRouterRegionInfo) ??
        getOpenRouterUnavailableReason(
          openRouterRegions.get(modelName),
          openRouterRegion,
        )
      );
    },
    [
      calculateModelProvider,
      openRouterRegion,
      openRouterRegionInfo,
      openRouterRegions,
      unavailableDecisionModels,
    ],
  );

  const calculateDefaultModel: ModelResolver = useCallback(
    (lastPickedModel, setupProviders, preferredProvider?) => {
      const lastPickedModelProvider = calculateModelProvider(
        lastPickedModel,
        preferredProvider,
      );

      const isLastPickedModelValid =
        !!lastPickedModelProvider &&
        setupProviders.includes(lastPickedModelProvider);

      if (isLastPickedModelValid) {
        return lastPickedModel;
      }

      const composedProviderType =
        preferredProvider ?? (first(setupProviders) || "");
      const providerType = parseComposedProviderType(composedProviderType);

      if (composedProviderType && providerType) {
        const { defaultModel, regionalFallbackModel } =
          PROVIDERS[providerType] ?? {};
        const availableDefaultModel = [
          defaultModel,
          regionalFallbackModel,
        ].find(
          (candidate) =>
            candidate &&
            !getModelUnavailableReason(candidate, composedProviderType),
        );
        return (
          availableDefaultModel ||
          (first(providerModels[composedProviderType])?.value ?? "")
        );
      }

      return "";
    },
    [calculateModelProvider, getModelUnavailableReason, providerModels],
  );

  return {
    providerModels,
    getProviderModels,
    calculateModelProvider,
    calculateDefaultModel,
    isDropdownModel,
    getModelUnavailableReason,
    openRouterRegion,
    // Defaults computed before the region arrives could start a prompt on a model the region doesn't serve.
    isPending: isPending || !isRegionFetched,
    isFetched: isFetched && isRegionFetched,
    isError,
    error,
    hasRegistryModels: some(
      fetched,
      (models, provider) =>
        KNOWN_PROVIDER_TYPES.has(provider) && !isEmpty(models),
    ),
  };
};

export default useLLMProviderModelsData;
