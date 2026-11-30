import { OpenRouterRegion, OpenRouterRegionInfo } from "@/types/providers";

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

export const getDecisionModelUnavailableReason = (
  model: string,
  regionInfo?: OpenRouterRegionInfo,
): string | undefined => {
  const unavailable = regionInfo?.unavailable_decision_models?.find(
    (decisionModel) => decisionModel.model === model,
  );
  const regional =
    unavailable && REGIONAL_OPENROUTER_REGIONS[unavailable.region];
  if (!regional) {
    return undefined;
  }

  // The server checks its decisions URL before the workspace's region, so a region that differs from the
  // workspace's can only come from the decisions URL.
  return unavailable.region === regionInfo?.region
    ? `Not available in OpenRouter's ${regional.shortName} region`
    : `Not available: this server's OpenRouter Decisions endpoint is in the ${regional.shortName} region`;
};
