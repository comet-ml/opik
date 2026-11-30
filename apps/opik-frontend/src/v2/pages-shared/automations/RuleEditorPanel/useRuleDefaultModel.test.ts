import { renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import {
  OpenRouterRegion,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
} from "@/types/providers";
import { LlmModelsByProvider } from "@/api/llm/useLlmModels";
import {
  RULE_DEFAULT_MODEL_BY_PROVIDER,
  RULE_LAST_PICKED_MODEL,
} from "./constants";
import useRuleDefaultModel, {
  calculateDecisionRuleDefaultModel,
  useCalculateRuleDefaultModel,
} from "./useRuleDefaultModel";
import { DECISION_MODELS } from "@/constants/decisionModels";

const registry = vi.hoisted(() => {
  const model = (id: string, label?: string, regions?: string[]) => ({
    id,
    label,
    structured_output: false,
    reasoning: false,
    regions,
  });
  return {
    data: {
      openai: [
        model("gpt-5.5", "GPT 5.5"),
        model("gpt-4o-mini", "GPT 4o Mini"),
        model("gpt-live-1"),
      ],
      openrouter: [
        model("openai/gpt-4o", "openai/gpt-4o", ["global"]),
        model("openai/gpt-5.5", "openai/gpt-5.5", ["global", "eu"]),
        model("mistralai/mistral-large", "mistralai/mistral-large", [
          "global",
          "eu",
          "us",
        ]),
      ],
    } as LlmModelsByProvider,
  };
});

const openRouterRegion = vi.hoisted(() => ({
  data: undefined as OpenRouterRegion | undefined,
  isFetched: true,
}));

vi.mock("@/api/llm/useLlmModels", () => ({
  default: () => ({
    data: registry.data,
    isPending: false,
    isFetched: true,
    isError: false,
    error: null,
  }),
}));

// Answers like a server whose two OpenRouter URLs are both in the region: Jev is listed as unavailable on eu and us.
vi.mock("@/api/provider-keys/useOpenRouterRegion", () => ({
  default: () => ({
    isFetched: openRouterRegion.isFetched,
    data: openRouterRegion.data && {
      region: openRouterRegion.data,
      unavailable_decision_models:
        openRouterRegion.data === "eu" || openRouterRegion.data === "us"
          ? ["~typesafe/jev-latest", "typesafe/jev-1.13"].map((model) => ({
              model,
              region: openRouterRegion.data,
            }))
          : [],
    },
  }),
}));

vi.mock("@/api/llm/useLlmModelProfiles", () => ({
  default: () => ({ data: undefined }),
}));

vi.mock("@/store/AppStore", () => ({
  default: vi.fn((selector) => selector({ activeWorkspaceName: "default" })),
}));

const providerKeys = vi.hoisted(() => ({ failed: false }));

vi.mock("@/api/provider-keys/useProviderKeys", () => {
  const data = {
    content: [
      {
        provider: PROVIDER_TYPE.OPEN_AI,
        ui_composed_provider: PROVIDER_TYPE.OPEN_AI,
      },
    ],
  };
  return {
    default: () =>
      providerKeys.failed
        ? { data: undefined, isPending: true, isFetched: true }
        : { data, isPending: false, isFetched: true },
  };
});

describe("useRuleDefaultModel", () => {
  beforeEach(() => {
    localStorage.clear();
    openRouterRegion.data = undefined;
    providerKeys.failed = false;
  });

  // A failed query with no data is pending again while it refetches; not ready here would unmount the form,
  // whose remount refetches the keys again, in a loop.
  it("stays ready while a failed keys request is retried", () => {
    providerKeys.failed = true;

    const { result } = renderHook(() => useRuleDefaultModel());

    expect(result.current.isReady).toBe(true);
  });

  it.each<[string, PROVIDER_MODEL_TYPE, PROVIDER_MODEL_TYPE | undefined]>([
    [
      "starts on a remembered pick from the picker",
      PROVIDER_MODEL_TYPE.GPT_4O_MINI,
      PROVIDER_MODEL_TYPE.GPT_4O_MINI,
    ],
    [
      "ignores a remembered pick that left the picker",
      PROVIDER_MODEL_TYPE.GPT_LIVE_1,
      RULE_DEFAULT_MODEL_BY_PROVIDER[PROVIDER_TYPE.OPEN_AI],
    ],
  ])("%s", (_, lastPicked, expected) => {
    localStorage.setItem(RULE_LAST_PICKED_MODEL, JSON.stringify(lastPicked));

    const { result } = renderHook(() => useRuleDefaultModel());

    expect(result.current.defaultModel).toEqual({
      model: expected,
      provider: PROVIDER_TYPE.OPEN_AI,
      decisionModel: DECISION_MODELS[0].value,
    });
  });
});

describe("useCalculateRuleDefaultModel in a regional OpenRouter setup", () => {
  const openRouter = [PROVIDER_TYPE.OPEN_ROUTER];

  beforeEach(() => {
    openRouterRegion.data = undefined;
  });

  it.each<[OpenRouterRegion | undefined, string]>([
    [undefined, "openai/gpt-5.5"],
    ["global", "openai/gpt-5.5"],
    ["eu", "openai/gpt-5.5"],
    ["us", "mistralai/mistral-large"],
  ])(
    "starts a new OpenRouter rule in the %s region on %s",
    (region, expected) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useCalculateRuleDefaultModel());

      expect(result.current("", openRouter)).toBe(expected);
    },
  );

  it.each<[OpenRouterRegion, string, string]>([
    ["eu", "mistralai/mistral-large", "mistralai/mistral-large"],
    ["eu", "openai/gpt-4o", "openai/gpt-5.5"],
  ])(
    "in the %s region, a remembered %s starts the rule on %s",
    (region, lastPicked, expected) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useCalculateRuleDefaultModel());

      expect(
        result.current(lastPicked as PROVIDER_MODEL_TYPE, openRouter),
      ).toBe(expected);
    },
  );
});

describe("the Decision model rule default", () => {
  beforeEach(() => {
    openRouterRegion.data = undefined;
  });

  it.each<[OpenRouterRegion | undefined, PROVIDER_MODEL_TYPE]>([
    [undefined, DECISION_MODELS[0].value],
    ["global", DECISION_MODELS[0].value],
    ["eu", PROVIDER_MODEL_TYPE.GPT_6_LUNA],
    ["us", PROVIDER_MODEL_TYPE.GPT_6_LUNA],
  ])(
    "with an OpenAI key, starts in the %s region on %s",
    (region, expected) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useRuleDefaultModel());

      expect(result.current.defaultModel.decisionModel).toBe(expected);
    },
  );

  it("starts on no model when Jev can't run and no Decisions API provider is set up", () => {
    expect(
      calculateDecisionRuleDefaultModel(
        [PROVIDER_TYPE.OPEN_ROUTER, PROVIDER_TYPE.ANTHROPIC],
        () => "Not available in OpenRouter's EU region",
      ),
    ).toBe("");
  });
});
