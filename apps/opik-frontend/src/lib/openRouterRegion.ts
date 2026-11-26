import { OpenRouterRegion, UnavailableDecisionModel } from "@/types/providers";
import { DECISION_MODELS } from "@/constants/decisionModels";

const OPENROUTER_REGION_NAMES: Partial<Record<OpenRouterRegion, string>> = {
  global: "Global",
  eu: "European Union",
  us: "United States",
};

const REGIONAL_OPENROUTER_REGIONS: Partial<
  Record<OpenRouterRegion, { shortName: string }>
> = {
  eu: { shortName: "EU" },
  us: { shortName: "US" },
};

export const getOpenRouterRegionName = (region?: OpenRouterRegion) =>
  region ? OPENROUTER_REGION_NAMES[region] : undefined;

const getRegionalUnavailableReason = (region?: OpenRouterRegion) => {
  const regional = region && REGIONAL_OPENROUTER_REGIONS[region];
  return regional
    ? `Not available in OpenRouter's ${regional.shortName} region`
    : undefined;
};

export const isRegionalOpenRouterRegion = (region?: OpenRouterRegion) =>
  Boolean(region && REGIONAL_OPENROUTER_REGIONS[region]);

// servedRegions is undefined when nobody checked where the model is served, which must never read as "not served".
export const getOpenRouterUnavailableReason = (
  servedRegions: readonly string[] | undefined,
  region?: OpenRouterRegion,
): string | undefined =>
  region && servedRegions && !servedRegions.includes(region)
    ? getRegionalUnavailableReason(region)
    : undefined;

export const getDecisionModelUnavailableReason = (
  model: string,
  unavailableDecisionModels?: UnavailableDecisionModel[],
): string | undefined =>
  getRegionalUnavailableReason(
    unavailableDecisionModels?.find(
      (decisionModel) => decisionModel.model === model,
    )?.region,
  );

export const getJevUnavailableReason = (
  unavailableDecisionModels?: UnavailableDecisionModel[],
): string | undefined => {
  const region = unavailableDecisionModels?.find(
    (decisionModel) => decisionModel.model === DECISION_MODELS[0].value,
  )?.region;
  const regional = region && REGIONAL_OPENROUTER_REGIONS[region];
  return regional
    ? `TypeSafe Jev is not available in OpenRouter's ${regional.shortName} region`
    : undefined;
};
