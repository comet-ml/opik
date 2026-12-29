import { OpenRouterRegion, OpenRouterRegionInfo } from "@/types/providers";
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

export const getOpenRouterRegionShortName = (region?: OpenRouterRegion) =>
  region ? REGIONAL_OPENROUTER_REGIONS[region]?.shortName : undefined;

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

const findDecisionModelRefusal = (
  model: string,
  regionInfo?: OpenRouterRegionInfo,
) => {
  const unavailable = regionInfo?.unavailable_decision_models?.find(
    (decisionModel) => decisionModel.model === model,
  );
  const regional =
    unavailable && REGIONAL_OPENROUTER_REGIONS[unavailable.region];
  return regional
    ? {
        shortName: regional.shortName,
        // The server checks its decisions URL before the workspace's region, so a region that differs from the
        // workspace's can only come from the decisions URL.
        byDecisionsEndpoint: unavailable.region !== regionInfo?.region,
      }
    : undefined;
};

export const getDecisionModelUnavailableReason = (
  model: string,
  regionInfo?: OpenRouterRegionInfo,
): string | undefined => {
  const refusal = findDecisionModelRefusal(model, regionInfo);
  if (!refusal) {
    return undefined;
  }
  return refusal.byDecisionsEndpoint
    ? `Not available: this server's OpenRouter Decisions endpoint is in the ${refusal.shortName} region`
    : `Not available in OpenRouter's ${refusal.shortName} region`;
};

export const getOpenRouterDecisionModelsUnavailableReason = (
  regionInfo?: OpenRouterRegionInfo,
): string | undefined => {
  const refusals = DECISION_MODELS.map(({ value }) =>
    findDecisionModelRefusal(value, regionInfo),
  );
  const [first] = refusals;
  if (!first || refusals.some((refusal) => !refusal)) {
    return undefined;
  }

  const reason = "OpenRouter decision models are not available";
  if (
    refusals.some(
      (refusal) =>
        refusal?.shortName !== first.shortName ||
        refusal?.byDecisionsEndpoint !== first.byDecisionsEndpoint,
    )
  ) {
    return reason;
  }
  return first.byDecisionsEndpoint
    ? `${reason}: this server's OpenRouter Decisions endpoint is in the ${first.shortName} region`
    : `${reason} in OpenRouter's ${first.shortName} region`;
};
