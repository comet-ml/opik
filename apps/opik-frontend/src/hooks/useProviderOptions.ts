import { useMemo } from "react";
import { PROVIDER_TYPE, ProviderObject } from "@/types/providers";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { PROVIDERS, PROVIDERS_OPTIONS } from "@/constants/providers";
import {
  buildComposedProviderKey,
  getProviderDisplayName,
  getProviderTypeLabel,
} from "@/lib/provider";
import useAppStore from "@/store/AppStore";
import useOpenRouterRegion from "@/api/provider-keys/useOpenRouterRegion";
import { ProviderGridOption } from "@/types/providers";

interface UseProviderOptionsParams {
  configuredProvidersList?: ProviderObject[];
  includeConfiguredStatus?: boolean;
  /**
   * Whether to include "Add new" options for Bedrock and Custom providers.
   * When true, adds options for creating new Bedrock/Custom provider instances.
   */
  includeAddNewOptions?: boolean;
}

export interface ProviderEnabledMap {
  [PROVIDER_TYPE.OPEN_AI]: boolean;
  [PROVIDER_TYPE.ANTHROPIC]: boolean;
  [PROVIDER_TYPE.GEMINI]: boolean;
  [PROVIDER_TYPE.OPEN_ROUTER]: boolean;
  [PROVIDER_TYPE.VERTEX_AI]: boolean;
  [PROVIDER_TYPE.BEDROCK]: boolean;
  [PROVIDER_TYPE.OLLAMA]: boolean;
  [PROVIDER_TYPE.CUSTOM]: boolean;
}

/**
 * Hook to get feature toggle enabled states for all providers.
 * Returns a memoized map of provider type to enabled state.
 */
export function useProviderEnabledMap(): ProviderEnabledMap {
  const isOpenAIEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.OPENAI_PROVIDER_ENABLED,
  );
  const isAnthropicEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.ANTHROPIC_PROVIDER_ENABLED,
  );
  const isGeminiEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.GEMINI_PROVIDER_ENABLED,
  );
  const isOpenRouterEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.OPENROUTER_PROVIDER_ENABLED,
  );
  const isVertexAIEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.VERTEXAI_PROVIDER_ENABLED,
  );
  const isBedrockEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.BEDROCK_PROVIDER_ENABLED,
  );
  const isCustomLLMEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.CUSTOMLLM_PROVIDER_ENABLED,
  );
  const isOllamaEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.OLLAMA_PROVIDER_ENABLED,
  );

  return useMemo(
    () => ({
      [PROVIDER_TYPE.OPEN_AI]: isOpenAIEnabled,
      [PROVIDER_TYPE.ANTHROPIC]: isAnthropicEnabled,
      [PROVIDER_TYPE.GEMINI]: isGeminiEnabled,
      [PROVIDER_TYPE.OPEN_ROUTER]: isOpenRouterEnabled,
      [PROVIDER_TYPE.VERTEX_AI]: isVertexAIEnabled,
      [PROVIDER_TYPE.BEDROCK]: isBedrockEnabled,
      [PROVIDER_TYPE.OLLAMA]: isOllamaEnabled,
      [PROVIDER_TYPE.CUSTOM]: isCustomLLMEnabled,
    }),
    [
      isOpenAIEnabled,
      isAnthropicEnabled,
      isGeminiEnabled,
      isOpenRouterEnabled,
      isVertexAIEnabled,
      isBedrockEnabled,
      isOllamaEnabled,
      isCustomLLMEnabled,
    ],
  );
}

/**
 * Hook to build provider options based on feature toggles.
 * Returns provider options filtered by feature toggles, optionally including
 * configured instances and "add new" options for Bedrock/Custom providers.
 *
 * @param configuredProvidersList - Optional list of already configured providers
 * @param includeConfiguredStatus - Whether to include isConfigured status and configured instances
 * @param includeAddNewOptions - Whether to include "Add new" options for Bedrock and Custom
 * @returns Array of provider options filtered by feature toggles
 */
export function useProviderOptions({
  configuredProvidersList,
  includeConfiguredStatus = false,
  includeAddNewOptions = false,
}: UseProviderOptionsParams = {}): ProviderGridOption[] {
  const providerEnabledMap = useProviderEnabledMap();
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data: openRouterRegionInfo } = useOpenRouterRegion({
    workspaceName,
  });
  const openRouterRegion = openRouterRegionInfo?.region;

  return useMemo(() => {
    const options: ProviderGridOption[] = [];

    // Filter standard providers based on feature flags (excludes Custom, Bedrock, Ollama, Opik Free)
    const standardProviders = PROVIDERS_OPTIONS.filter((option) => {
      if (
        option.value === PROVIDER_TYPE.CUSTOM ||
        option.value === PROVIDER_TYPE.OPIK_FREE ||
        option.value === PROVIDER_TYPE.BEDROCK ||
        option.value === PROVIDER_TYPE.OLLAMA
      ) {
        return false;
      }
      return providerEnabledMap[option.value];
    });

    standardProviders.forEach((option) => {
      const configuredProvider = includeConfiguredStatus
        ? configuredProvidersList?.find((key) => key.provider === option.value)
        : undefined;

      options.push({
        value: buildComposedProviderKey(option.value),
        label: getProviderTypeLabel(option.value, openRouterRegion),
        providerType: option.value,
        configuredId: configuredProvider?.id,
        isConfigured: Boolean(configuredProvider),
      });
    });

    // Add configured Bedrock instances if requested and enabled
    if (providerEnabledMap[PROVIDER_TYPE.BEDROCK] && includeConfiguredStatus) {
      const bedrockProviders =
        configuredProvidersList?.filter(
          (key) => key.provider === PROVIDER_TYPE.BEDROCK,
        ) || [];

      bedrockProviders.forEach((bedrockProvider) => {
        options.push({
          value: bedrockProvider.ui_composed_provider,
          label: getProviderDisplayName(bedrockProvider),
          providerType: PROVIDER_TYPE.BEDROCK,
          configuredId: bedrockProvider.id,
          isConfigured: true,
        });
      });
    }

    // Add configured Custom provider instances if requested and enabled
    if (providerEnabledMap[PROVIDER_TYPE.CUSTOM] && includeConfiguredStatus) {
      const customProviders =
        configuredProvidersList?.filter(
          (key) => key.provider === PROVIDER_TYPE.CUSTOM,
        ) || [];

      customProviders.forEach((customProvider) => {
        options.push({
          value: customProvider.ui_composed_provider,
          label: getProviderDisplayName(customProvider),
          providerType: PROVIDER_TYPE.CUSTOM,
          configuredId: customProvider.id,
          isConfigured: true,
        });
      });
    }

    // Add configured Ollama provider instances if requested and enabled
    if (providerEnabledMap[PROVIDER_TYPE.OLLAMA] && includeConfiguredStatus) {
      const ollamaProviders =
        configuredProvidersList?.filter(
          (key) => key.provider === PROVIDER_TYPE.OLLAMA,
        ) || [];

      ollamaProviders.forEach((ollamaProvider) => {
        options.push({
          value: ollamaProvider.ui_composed_provider,
          label: getProviderDisplayName(ollamaProvider),
          providerType: PROVIDER_TYPE.OLLAMA,
          configuredId: ollamaProvider.id,
          isConfigured: true,
        });
      });
    }

    // Add "Add new" options for Bedrock, Ollama, and Custom if requested
    if (includeAddNewOptions) {
      const addNewProviderTypes = [
        PROVIDER_TYPE.BEDROCK,
        PROVIDER_TYPE.OLLAMA,
        PROVIDER_TYPE.CUSTOM,
      ] as const;

      for (const type of addNewProviderTypes) {
        if (providerEnabledMap[type]) {
          options.push({
            value: buildComposedProviderKey(type),
            label: PROVIDERS[type].label,
            providerType: type,
          });
        }
      }
    }

    return options;
  }, [
    configuredProvidersList,
    providerEnabledMap,
    includeConfiguredStatus,
    includeAddNewOptions,
    openRouterRegion,
  ]);
}
