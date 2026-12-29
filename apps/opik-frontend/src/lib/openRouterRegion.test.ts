import { describe, expect, it } from "vitest";

import { DECISION_MODELS } from "@/constants/decisionModels";
import {
  getDecisionModelUnavailableReason,
  getOpenRouterDecisionModelsUnavailableReason,
  getOpenRouterRegionName,
  getOpenRouterUnavailableReason,
  isRegionalOpenRouterRegion,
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

describe("isRegionalOpenRouterRegion", () => {
  it.each([
    ["eu", true],
    ["us", true],
    ["global", false],
    ["unknown", false],
    [undefined, false],
  ] as const)("is %s regional: %s", (region, regional) => {
    expect(isRegionalOpenRouterRegion(region)).toBe(regional);
  });
});

describe("getOpenRouterUnavailableReason", () => {
  it("names the region a model's hosts leave out", () => {
    expect(getOpenRouterUnavailableReason(["global", "us"], "eu")).toBe(
      "Not available in OpenRouter's EU region",
    );
    expect(getOpenRouterUnavailableReason([], "us")).toBe(
      "Not available in OpenRouter's US region",
    );
  });

  it("keeps a model its region serves", () => {
    expect(
      getOpenRouterUnavailableReason(["global", "eu"], "eu"),
    ).toBeUndefined();
  });

  it("keeps a model nobody checked the regions of", () => {
    expect(getOpenRouterUnavailableReason(undefined, "eu")).toBeUndefined();
  });

  it.each(["global", "unknown", undefined] as const)(
    "keeps every model for %s",
    (region) => {
      expect(getOpenRouterUnavailableReason([], region)).toBeUndefined();
    },
  );
});

describe("getOpenRouterDecisionModelsUnavailableReason", () => {
  const allUnavailableIn = (
    unservedRegion: "eu" | "us",
    region: OpenRouterRegion = unservedRegion,
  ): OpenRouterRegionInfo => ({
    region,
    unavailable_decision_models: DECISION_MODELS.map(({ value: model }) => ({
      model,
      region: unservedRegion,
    })),
  });

  it.each([
    [
      "eu",
      "OpenRouter decision models are not available in OpenRouter's EU region",
    ],
    [
      "us",
      "OpenRouter decision models are not available in OpenRouter's US region",
    ],
  ] as const)("names the shared %s restriction", (region, reason) => {
    expect(
      getOpenRouterDecisionModelsUnavailableReason(allUnavailableIn(region)),
    ).toBe(reason);
  });

  it("names the server's decisions endpoint when the workspace is on global", () => {
    expect(
      getOpenRouterDecisionModelsUnavailableReason(
        allUnavailableIn("eu", "global"),
      ),
    ).toBe(
      "OpenRouter decision models are not available: this server's OpenRouter Decisions endpoint is in the EU region",
    );
  });

  it("omits the region when the refusals differ", () => {
    expect(
      getOpenRouterDecisionModelsUnavailableReason({
        region: "global",
        unavailable_decision_models: DECISION_MODELS.map(
          ({ value }, index) => ({
            model: value,
            region: index === 0 ? "eu" : "us",
          }),
        ),
      }),
    ).toBe("OpenRouter decision models are not available");
  });

  it.each(DECISION_MODELS)(
    "stays silent when $value is available",
    ({ value }) => {
      expect(
        getOpenRouterDecisionModelsUnavailableReason({
          region: "eu",
          unavailable_decision_models: DECISION_MODELS.filter(
            (model) => model.value !== value,
          ).map((model) => ({ model: model.value, region: "eu" })),
        }),
      ).toBeUndefined();
    },
  );

  it.each<OpenRouterRegionInfo | undefined>([
    { region: "global", unavailable_decision_models: [] },
    undefined,
  ])("says nothing when the server lists none (%j)", (regionInfo) => {
    expect(
      getOpenRouterDecisionModelsUnavailableReason(regionInfo),
    ).toBeUndefined();
  });
});
