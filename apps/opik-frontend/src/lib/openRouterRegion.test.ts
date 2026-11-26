import { describe, expect, it } from "vitest";

import {
  getDecisionModelUnavailableReason,
  getJevUnavailableReason,
  getOpenRouterRegionName,
  getOpenRouterUnavailableReason,
  isRegionalOpenRouterRegion,
} from "@/lib/openRouterRegion";
import { PROVIDER_MODEL_TYPE } from "@/types/providers";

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
  const JEV_UNAVAILABLE_IN = (region: "eu" | "us") =>
    JEV_MODELS.map((model) => ({ model, region }));

  it.each(JEV_MODELS)("names the region the server lists for %s", (model) => {
    expect(
      getDecisionModelUnavailableReason(model, JEV_UNAVAILABLE_IN("eu")),
    ).toBe("Not available in OpenRouter's EU region");
    expect(
      getDecisionModelUnavailableReason(model, JEV_UNAVAILABLE_IN("us")),
    ).toBe("Not available in OpenRouter's US region");
  });

  it.each([[], undefined])(
    "keeps Jev available when the server lists nothing (%j)",
    (unavailable) => {
      expect(
        getDecisionModelUnavailableReason(JEV_MODELS[0], unavailable),
      ).toBeUndefined();
    },
  );

  it("keeps GPT 6 Luna available while Jev is listed", () => {
    expect(
      getDecisionModelUnavailableReason(
        PROVIDER_MODEL_TYPE.GPT_6_LUNA,
        JEV_UNAVAILABLE_IN("eu"),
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

describe("getJevUnavailableReason", () => {
  it.each([
    ["eu", "TypeSafe Jev is not available in OpenRouter's EU region"],
    ["us", "TypeSafe Jev is not available in OpenRouter's US region"],
  ] as const)(
    "says Jev can't run when the server lists it in %s",
    (region, reason) => {
      expect(
        getJevUnavailableReason(JEV_MODELS.map((model) => ({ model, region }))),
      ).toBe(reason);
    },
  );

  it.each([[], undefined])(
    "says nothing when the server lists none (%j)",
    (unavailable) => {
      expect(getJevUnavailableReason(unavailable)).toBeUndefined();
    },
  );
});
