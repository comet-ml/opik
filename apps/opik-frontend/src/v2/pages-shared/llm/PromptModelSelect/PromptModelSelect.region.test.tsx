import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";

import PromptModelSelect from "./PromptModelSelect";
import {
  OpenRouterRegion,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
  ProviderObject,
} from "@/types/providers";
import { LlmModelsByProvider } from "@/api/llm/useLlmModels";
import { TooltipProvider } from "@/ui/tooltip";

const openRouterRegion = vi.hoisted(() => ({
  data: undefined as OpenRouterRegion | undefined,
  isFetched: true,
}));

const REGISTRY: LlmModelsByProvider = {
  [PROVIDER_TYPE.OPEN_ROUTER]: [
    {
      id: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
      label: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
      structured_output: true,
      reasoning: true,
      regions: ["global", "eu", "us"],
    },
    {
      id: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
      label: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
      structured_output: true,
      reasoning: false,
      regions: ["global"],
    },
  ],
};

vi.mock("@/api/llm/useLlmModels", () => ({
  default: () => ({ data: REGISTRY, isPending: false, isFetched: true }),
}));
vi.mock("@/api/llm/useLlmModelProfiles", () => ({
  default: () => ({ data: undefined }),
}));
vi.mock("@/hooks/useOpenAICompatibleModels", () => ({
  default: () => ({}),
}));
vi.mock("@/api/provider-keys/useOpenRouterRegion", () => ({
  default: () => ({
    isFetched: openRouterRegion.isFetched,
    data: openRouterRegion.data && {
      region: openRouterRegion.data,
      unavailable_decision_models: [],
    },
  }),
}));
vi.mock("@/store/AppStore", () => ({
  default: (selector: (state: { activeWorkspaceName: string }) => unknown) =>
    selector({ activeWorkspaceName: "default" }),
}));
vi.mock("@/api/provider-keys/useProviderKeys", () => ({
  default: () => ({
    data: {
      content: [
        {
          id: PROVIDER_TYPE.OPEN_ROUTER,
          created_at: "",
          provider: PROVIDER_TYPE.OPEN_ROUTER,
          ui_composed_provider: PROVIDER_TYPE.OPEN_ROUTER,
          configuration: {},
          read_only: false,
        } as ProviderObject,
      ],
    },
  }),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canUpdateAIProviders: false } }),
}));

const renderPicker = (value: PROVIDER_MODEL_TYPE) =>
  render(
    <TooltipProvider>
      <PromptModelSelect
        compact
        value={value}
        provider={PROVIDER_TYPE.OPEN_ROUTER}
        workspaceName="default"
        onChange={vi.fn()}
      />
    </TooltipProvider>,
  );

const openRouterOptions = (groupLabel = "OpenRouter") => {
  fireEvent.keyDown(screen.getByRole("combobox"), { key: "Enter" });
  fireEvent.mouseEnter(screen.getByText(groupLabel));
  return within(screen.getByRole("dialog"))
    .getAllByRole("option")
    .map((option) => option.textContent);
};

describe("PromptModelSelect in a regional OpenRouter setup", () => {
  beforeEach(() => {
    openRouterRegion.data = undefined;
  });

  it("keeps a saved model the EU region doesn't serve and says why", () => {
    openRouterRegion.data = "eu";
    renderPicker(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O);

    expect(screen.getByRole("combobox")).toHaveTextContent(
      PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
    );
    expect(screen.getByTestId("model-unavailable-reason")).toHaveTextContent(
      "Not available in OpenRouter's EU region",
    );
  });

  it("lists only the OpenRouter models the EU region serves, under OpenRouter (EU)", () => {
    openRouterRegion.data = "eu";
    renderPicker(PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5);

    expect(screen.queryByTestId("model-unavailable-reason")).toBeNull();
    expect(openRouterOptions("OpenRouter (EU)")).toEqual([
      PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
    ]);
  });

  it("lists every OpenRouter model and warns about none on a global server", () => {
    openRouterRegion.data = "global";
    renderPicker(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O);

    expect(screen.queryByTestId("model-unavailable-reason")).toBeNull();
    expect(openRouterOptions()).toEqual(
      expect.arrayContaining([
        PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
        PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
      ]),
    );
  });
});
