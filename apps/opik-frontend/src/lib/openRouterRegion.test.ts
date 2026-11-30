import { describe, expect, it } from "vitest";

import {
  getDecisionModelUnavailableReason,
  getOpenRouterRegionName,
} from "@/lib/openRouterRegion";
import {
  OpenRouterRegion,
  OpenRouterRegionInfo,
  PROVIDER_MODEL_TYPE,
} from "@/types/providers";

const JEV_MODELS = ["~typesafe/jev-latest", "typesafe/jev-1.13"];

describe("getOpenRouterRegionName", () => {
  it.each([
    ["global", "Global"],
    ["eu", "European Union"],
    ["us", "United States"],
  ] as const)("names the %s region", (region, name) => {
    expect(getOpenRouterRegionName(region)).toBe(name);
  });

  it.each(["unknown", undefined] as const)("names nothing for %s", (region) => {
    expect(getOpenRouterRegionName(region)).toBeUndefined();
  });
});

describe("getDecisionModelUnavailableReason", () => {
  const jevUnavailableIn = (
    unservedRegion: "eu" | "us",
    region: OpenRouterRegion = unservedRegion,
  ): OpenRouterRegionInfo => ({
    region,
    unavailable_decision_models: JEV_MODELS.map((model) => ({
      model,
      region: unservedRegion,
    })),
  });

  it.each(JEV_MODELS)("names the workspace's region for %s", (model) => {
    expect(
      getDecisionModelUnavailableReason(model, jevUnavailableIn("eu")),
    ).toBe("Not available in OpenRouter's EU region");
    expect(
      getDecisionModelUnavailableReason(model, jevUnavailableIn("us")),
    ).toBe("Not available in OpenRouter's US region");
  });

  it.each<OpenRouterRegion>(["global", "unknown", "us"])(
    "names the server's decisions endpoint when the workspace's region is %s",
    (region) => {
      expect(
        getDecisionModelUnavailableReason(
          JEV_MODELS[0],
          jevUnavailableIn("eu", region),
        ),
      ).toBe(
        "Not available: this server's OpenRouter Decisions endpoint is in the EU region",
      );
    },
  );

  it.each<OpenRouterRegionInfo | undefined>([
    { region: "global", unavailable_decision_models: [] },
    { region: "eu" },
    undefined,
  ])("keeps Jev available when the server lists nothing (%j)", (regionInfo) => {
    expect(
      getDecisionModelUnavailableReason(JEV_MODELS[0], regionInfo),
    ).toBeUndefined();
  });

  it("keeps GPT 6 Luna available while Jev is listed", () => {
    expect(
      getDecisionModelUnavailableReason(
        PROVIDER_MODEL_TYPE.GPT_6_LUNA,
        jevUnavailableIn("eu"),
      ),
    ).toBeUndefined();
  });
});
