import { renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import {
  OpenRouterRegion,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
} from "@/types/providers";
import useLLMProviderModelsData from "./useLLMProviderModelsData";
import { getProviderFromModel } from "@/lib/provider";
import { getLatestModelFlags } from "@/lib/modelRegistryStore";
import { DECISION_MODELS } from "@/constants/decisionModels";
import { LlmModelsByProvider } from "@/api/llm/useLlmModels";

const registry = vi.hoisted(() => ({
  data: undefined as LlmModelsByProvider | undefined,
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

vi.mock("@/api/llm/useLlmModelProfiles", () => ({
  default: () => ({ data: undefined }),
}));

vi.mock("@/hooks/useOpenAICompatibleModels", () => ({
  default: () => ({}),
}));

const openRouterRegion = vi.hoisted(() => ({
  data: undefined as OpenRouterRegion | undefined,
  unavailableDecisionModels: undefined as
    | { model: string; region: OpenRouterRegion }[]
    | undefined,
  isFetched: true,
}));

// Answers like a server whose two OpenRouter URLs are both in the region (Jev unavailable on eu and us), unless a test
// sets its own unavailableDecisionModels.
vi.mock("@/api/provider-keys/useOpenRouterRegion", () => ({
  default: () => ({
    isFetched: openRouterRegion.isFetched,
    data: openRouterRegion.data && {
      region: openRouterRegion.data,
      unavailable_decision_models:
        openRouterRegion.unavailableDecisionModels ??
        (openRouterRegion.data === "eu" || openRouterRegion.data === "us"
          ? ["~typesafe/jev-latest", "typesafe/jev-1.13"].map((model) => ({
              model,
              region: openRouterRegion.data,
            }))
          : []),
    },
  }),
}));

const GEMINI_2_5_PRO = {
  id: PROVIDER_MODEL_TYPE.GEMINI_2_5_PRO,
  label: "Gemini 2.5 Pro",
  structured_output: true,
  reasoning: true,
};

const GEMINI_AND_VERTEX_REGISTRY: LlmModelsByProvider = {
  [PROVIDER_TYPE.GEMINI]: [GEMINI_2_5_PRO],
  [PROVIDER_TYPE.VERTEX_AI]: [
    { ...GEMINI_2_5_PRO, qualified_name: "vertex_ai/gemini-2.5-pro" },
  ],
};

beforeEach(() => {
  registry.data = GEMINI_AND_VERTEX_REGISTRY;
  openRouterRegion.data = undefined;
  openRouterRegion.unavailableDecisionModels = undefined;
  openRouterRegion.isFetched = true;
});

describe("useLLMProviderModelsData", () => {
  it("uses provider hints to resolve legacy bare Vertex AI model ids", () => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.calculateModelProvider(PROVIDER_MODEL_TYPE.GEMINI_2_5_PRO),
    ).toBe(PROVIDER_TYPE.GEMINI);

    expect(
      result.current.calculateModelProvider(
        PROVIDER_MODEL_TYPE.GEMINI_2_5_PRO,
        PROVIDER_TYPE.VERTEX_AI,
      ),
    ).toBe(PROVIDER_TYPE.VERTEX_AI);

    expect(
      result.current.calculateModelProvider(
        PROVIDER_MODEL_TYPE.GEMINI_2_5_PRO,
        PROVIDER_TYPE.GEMINI,
      ),
    ).toBe(PROVIDER_TYPE.GEMINI);
  });

  it("resolves decisions models to OpenRouter without listing them in the dropdown", () => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    DECISION_MODELS.forEach(({ value }) => {
      expect(result.current.calculateModelProvider(value)).toBe(
        PROVIDER_TYPE.OPEN_ROUTER,
      );
      expect(getProviderFromModel(value)).toBe(PROVIDER_TYPE.OPEN_ROUTER);
      // Only callers that opt in (the rule dialog) list them.
      expect(
        result.current.providerModels[PROVIDER_TYPE.OPEN_ROUTER]?.map(
          (m) => m.value,
        ) ?? [],
      ).not.toContain(value);
    });
  });
});

describe("useLLMProviderModelsData OpenRouter lists", () => {
  it("indexes the parameters and effort levels the registry sends", () => {
    registry.data = {
      [PROVIDER_TYPE.OPEN_ROUTER]: [
        {
          id: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO,
          label: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO,
          structured_output: true,
          reasoning: false,
          supported_parameters: ["max_tokens", "reasoning_effort"],
          reasoning_efforts: ["high", "low"],
        },
      ],
    };

    renderHook(() => useLLMProviderModelsData());

    expect(
      getLatestModelFlags(PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO),
    ).toMatchObject({
      supportedParameters: ["max_tokens", "reasoning_effort"],
      reasoningEfforts: ["high", "low"],
    });
  });
});

describe("useLLMProviderModelsData model flags", () => {
  it("reads the registry's snake_case fields", () => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.providerModels[PROVIDER_TYPE.VERTEX_AI]?.map(
        (m) => m.value,
      ),
    ).toEqual(["vertex_ai/gemini-2.5-pro"]);
    expect(getLatestModelFlags("vertex_ai/gemini-2.5-pro")).toEqual({
      reasoning: true,
      structuredOutput: true,
    });
  });

  const GEMINI_ENTRY = {
    id: "gemini-shared",
    label: "Gemini Shared",
    structured_output: false,
    reasoning: false,
  };
  const VERTEX_ENTRY = {
    id: "gemini-shared",
    qualified_name: "vertex_ai/gemini-shared",
    label: "Gemini Shared",
    structured_output: true,
    reasoning: true,
  };

  it.each<[string, LlmModelsByProvider]>([
    [
      "Gemini first",
      {
        [PROVIDER_TYPE.GEMINI]: [GEMINI_ENTRY],
        [PROVIDER_TYPE.VERTEX_AI]: [VERTEX_ENTRY],
      },
    ],
    [
      "Vertex AI first",
      {
        [PROVIDER_TYPE.VERTEX_AI]: [VERTEX_ENTRY],
        [PROVIDER_TYPE.GEMINI]: [GEMINI_ENTRY],
      },
    ],
    [
      "an unknown provider last",
      {
        [PROVIDER_TYPE.GEMINI]: [GEMINI_ENTRY],
        [PROVIDER_TYPE.VERTEX_AI]: [VERTEX_ENTRY],
        "acme-llm": [
          { ...GEMINI_ENTRY, structured_output: true, reasoning: true },
        ],
      },
    ],
  ])(
    "keeps Gemini and Vertex AI flags apart for a shared bare id (%s)",
    (_, data) => {
      registry.data = data;
      renderHook(() => useLLMProviderModelsData());

      expect(getLatestModelFlags("gemini-shared")).toEqual({
        reasoning: false,
        structuredOutput: false,
      });
      expect(getLatestModelFlags("vertex_ai/gemini-shared")).toEqual({
        reasoning: true,
        structuredOutput: true,
      });
    },
  );

  it("still resolves a bare id that only Vertex AI lists", () => {
    registry.data = { [PROVIDER_TYPE.VERTEX_AI]: [VERTEX_ENTRY] };
    renderHook(() => useLLMProviderModelsData());

    expect(getLatestModelFlags("gemini-shared")).toEqual({
      reasoning: true,
      structuredOutput: true,
    });
  });
});

describe("useLLMProviderModelsData hasRegistryModels", () => {
  it("is true when a known provider has models", () => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(result.current.hasRegistryModels).toBe(true);
  });

  it.each<[string, LlmModelsByProvider | undefined]>([
    ["the registry has not answered", undefined],
    [
      "every provider has an empty model list",
      { [PROVIDER_TYPE.OPEN_AI]: [], [PROVIDER_TYPE.ANTHROPIC]: [] },
    ],
    ["only an unknown provider has models", { "acme-llm": [GEMINI_2_5_PRO] }],
  ])("is false when %s", (_, data) => {
    registry.data = data;
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(result.current.hasRegistryModels).toBe(false);
  });
});

const model = (
  id: PROVIDER_MODEL_TYPE,
  extra: { label?: string; qualified_name?: string; regions?: string[] } = {},
) => ({ id, structured_output: false, reasoning: false, ...extra });

const PICKER_REGISTRY: LlmModelsByProvider = {
  [PROVIDER_TYPE.OPEN_AI]: [
    model(PROVIDER_MODEL_TYPE.GPT_4O_MINI, { label: "GPT 4o Mini" }),
    model(PROVIDER_MODEL_TYPE.GPT_LIVE_1),
  ],
  [PROVIDER_TYPE.GEMINI]: [
    model(PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH, { label: "Gemini 2.5 Flash" }),
    model(PROVIDER_MODEL_TYPE.GEMINI_OMNI_1_1_FLASH),
    model(PROVIDER_MODEL_TYPE.LYRIA_3_5),
  ],
  [PROVIDER_TYPE.VERTEX_AI]: [
    model(PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH, {
      qualified_name: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_FLASH,
      label: "Gemini 2.5 Flash",
    }),
    model(PROVIDER_MODEL_TYPE.GEMINI_OMNI_1_1_FLASH, {
      qualified_name: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_OMNI_1_1_FLASH,
    }),
  ],
};

describe("useLLMProviderModelsData isDropdownModel", () => {
  beforeEach(() => {
    registry.data = PICKER_REGISTRY;
  });

  it.each<[PROVIDER_MODEL_TYPE | "", PROVIDER_TYPE | "", boolean]>([
    [PROVIDER_MODEL_TYPE.GPT_4O_MINI, PROVIDER_TYPE.OPEN_AI, true],
    [PROVIDER_MODEL_TYPE.GPT_LIVE_1, PROVIDER_TYPE.OPEN_AI, false],
    [PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH, PROVIDER_TYPE.GEMINI, true],
    [PROVIDER_MODEL_TYPE.GEMINI_OMNI_1_1_FLASH, PROVIDER_TYPE.GEMINI, false],
    [PROVIDER_MODEL_TYPE.LYRIA_3_5, PROVIDER_TYPE.GEMINI, false],
    [PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH, PROVIDER_TYPE.VERTEX_AI, true],
    [
      PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_FLASH,
      PROVIDER_TYPE.VERTEX_AI,
      true,
    ],
    [
      PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_OMNI_1_1_FLASH,
      PROVIDER_TYPE.VERTEX_AI,
      false,
    ],
    [PROVIDER_MODEL_TYPE.GPT_4O_MINI, PROVIDER_TYPE.GEMINI, false],
    ["", PROVIDER_TYPE.OPEN_AI, false],
    [PROVIDER_MODEL_TYPE.GPT_4O_MINI, "", false],
  ])("%j under %j is in the picker: %s", (modelName, provider, expected) => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(result.current.isDropdownModel(modelName, provider)).toBe(expected);
  });

  it("keeps a stored model that left the picker valid, so stored prompts keep it", () => {
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.calculateModelProvider(PROVIDER_MODEL_TYPE.GPT_LIVE_1),
    ).toBe(PROVIDER_TYPE.OPEN_AI);
    expect(
      result.current.calculateDefaultModel(PROVIDER_MODEL_TYPE.GPT_LIVE_1, [
        PROVIDER_TYPE.OPEN_AI,
      ]),
    ).toBe(PROVIDER_MODEL_TYPE.GPT_LIVE_1);
  });
});

const UNCHECKED_MODEL = "acme/unchecked" as PROVIDER_MODEL_TYPE;

const REGIONS_REGISTRY: LlmModelsByProvider = {
  [PROVIDER_TYPE.OPEN_AI]: [
    model(PROVIDER_MODEL_TYPE.GPT_4O_MINI, { label: "GPT 4o Mini" }),
  ],
  [PROVIDER_TYPE.OPEN_ROUTER]: [
    model(PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5, {
      label: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
      regions: ["global", "eu", "us"],
    }),
    model(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O, {
      label: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
      regions: ["global"],
    }),
    model(UNCHECKED_MODEL, { label: UNCHECKED_MODEL }),
  ],
};

const openRouterPicker = (models: { value: string }[] | undefined) =>
  (models ?? []).map((m) => m.value);

describe("useLLMProviderModelsData OpenRouter regions", () => {
  beforeEach(() => {
    registry.data = REGIONS_REGISTRY;
  });

  it.each<OpenRouterRegion | undefined>(["global", "unknown", undefined])(
    "lists every OpenRouter model when the region is %s",
    (region) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useLLMProviderModelsData());

      expect(
        openRouterPicker(
          result.current.providerModels[PROVIDER_TYPE.OPEN_ROUTER],
        ),
      ).toEqual([
        PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        UNCHECKED_MODEL,
      ]);
      expect(
        result.current.getModelUnavailableReason(
          PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        ),
      ).toBeUndefined();
    },
  );

  it.each<OpenRouterRegion>(["eu", "us"])(
    "hides the OpenRouter models the %s region doesn't serve, but not the unchecked ones",
    (region) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useLLMProviderModelsData());

      expect(
        openRouterPicker(
          result.current.providerModels[PROVIDER_TYPE.OPEN_ROUTER],
        ),
      ).toEqual([PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5, UNCHECKED_MODEL]);
      expect(
        openRouterPicker(result.current.providerModels[PROVIDER_TYPE.OPEN_AI]),
      ).toEqual([PROVIDER_MODEL_TYPE.GPT_4O_MINI]);
    },
  );

  it("keeps a hidden model resolvable, outside the picker", () => {
    openRouterRegion.data = "eu";
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.calculateModelProvider(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O),
    ).toBe(PROVIDER_TYPE.OPEN_ROUTER);
    expect(getProviderFromModel(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O)).toBe(
      PROVIDER_TYPE.OPEN_ROUTER,
    );
    expect(
      result.current.isDropdownModel(
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        PROVIDER_TYPE.OPEN_ROUTER,
      ),
    ).toBe(false);
  });

  it.each<[PROVIDER_MODEL_TYPE, PROVIDER_TYPE | undefined, string | undefined]>(
    [
      [
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        PROVIDER_TYPE.OPEN_ROUTER,
        "Not available in OpenRouter's EU region",
      ],
      [
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        undefined,
        "Not available in OpenRouter's EU region",
      ],
      [
        DECISION_MODELS[0].value,
        undefined,
        "Not available in OpenRouter's EU region",
      ],
      [
        PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
        PROVIDER_TYPE.OPEN_ROUTER,
        undefined,
      ],
      [UNCHECKED_MODEL, PROVIDER_TYPE.OPEN_ROUTER, undefined],
      [PROVIDER_MODEL_TYPE.GPT_4O_MINI, PROVIDER_TYPE.OPEN_AI, undefined],
    ],
  )(
    "names why %s under %s can't run in the EU region: %s",
    (modelName, provider, reason) => {
      openRouterRegion.data = "eu";
      const { result } = renderHook(() => useLLMProviderModelsData());

      expect(
        result.current.getModelUnavailableReason(modelName, provider),
      ).toBe(reason);
    },
  );

  it("keeps a stored model the region doesn't serve instead of swapping it", () => {
    openRouterRegion.data = "eu";
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.calculateDefaultModel(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O, [
        PROVIDER_TYPE.OPEN_ROUTER,
      ]),
    ).toBe(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O);
  });

  it.each<[OpenRouterRegion | undefined, PROVIDER_MODEL_TYPE]>([
    ["eu", PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5],
    ["us", PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5],
    ["global", PROVIDER_MODEL_TYPE.OPENAI_GPT_4O],
    [undefined, PROVIDER_MODEL_TYPE.OPENAI_GPT_4O],
  ])(
    "starts a new OpenRouter prompt in the %s region on %s",
    (region, expected) => {
      openRouterRegion.data = region;
      const { result } = renderHook(() => useLLMProviderModelsData());

      expect(
        result.current.calculateDefaultModel("", [PROVIDER_TYPE.OPEN_ROUTER]),
      ).toBe(expected);
    },
  );

  it.each<[PROVIDER_MODEL_TYPE, string[]]>([
    [PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5, ["global", "eu", "us"]],
    [PROVIDER_MODEL_TYPE.AMAZON_NOVA_2_LITE_V1, ["global"]],
  ])(
    "starts a new EU prompt on %s when openai/gpt-5.5 is served in %j and another EU model is listed first",
    (expected, fallbackRegions) => {
      registry.data = {
        [PROVIDER_TYPE.OPEN_ROUTER]: [
          model(PROVIDER_MODEL_TYPE.AMAZON_NOVA_2_LITE_V1, {
            label: PROVIDER_MODEL_TYPE.AMAZON_NOVA_2_LITE_V1,
            regions: ["global", "eu", "us"],
          }),
          model(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O, {
            label: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
            regions: ["global"],
          }),
          model(PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5, {
            label: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
            regions: fallbackRegions,
          }),
        ],
      };
      openRouterRegion.data = "eu";
      const { result } = renderHook(() => useLLMProviderModelsData());

      expect(
        result.current.calculateDefaultModel("", [PROVIDER_TYPE.OPEN_ROUTER]),
      ).toBe(expected);
    },
  );

  it("names Jev's reason when only the server's decisions URL is regional", () => {
    openRouterRegion.data = "global";
    openRouterRegion.unavailableDecisionModels = [
      { model: "~typesafe/jev-latest", region: "eu" },
    ];
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(
      result.current.getModelUnavailableReason(
        "~typesafe/jev-latest" as PROVIDER_MODEL_TYPE,
        PROVIDER_TYPE.OPEN_ROUTER,
      ),
    ).toBe(
      "Not available: this server's OpenRouter Decisions endpoint is in the EU region",
    );
    expect(
      result.current.getModelUnavailableReason(
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
        PROVIDER_TYPE.OPEN_ROUTER,
      ),
    ).toBeUndefined();
  });

  it("is not ready until the region has answered", () => {
    openRouterRegion.isFetched = false;
    const { result } = renderHook(() => useLLMProviderModelsData());

    expect(result.current.isFetched).toBe(false);
    expect(result.current.isPending).toBe(true);
  });
});
