import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";

import OptimizationModelSelect from "./OptimizationModelSelect";
import { PROVIDER_MODEL_TYPE, PROVIDER_TYPE } from "@/types/providers";
import { TooltipProvider } from "@/ui/tooltip";

const getModelUnavailableReason = vi.hoisted(() =>
  vi.fn<(model: string) => string | undefined>(),
);

vi.mock("@/hooks/useLLMProviderModelsData", () => ({
  default: () => ({
    providerModels: {
      [PROVIDER_TYPE.OPEN_ROUTER]: [
        {
          value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
          label: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
        },
      ],
    },
    getModelUnavailableReason,
  }),
}));
vi.mock("@/store/AppStore", () => ({
  default: (selector: (state: { activeWorkspaceName: string }) => unknown) =>
    selector({ activeWorkspaceName: "default" }),
}));
vi.mock("@/api/provider-keys/useProviderKeys", () => ({
  default: () => ({ data: { content: [] } }),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canUpdateAIProviders: false } }),
}));

const renderPicker = (value: PROVIDER_MODEL_TYPE) =>
  render(
    <TooltipProvider>
      <OptimizationModelSelect value={value} onChange={vi.fn()} />
    </TooltipProvider>,
  );

describe("OptimizationModelSelect", () => {
  beforeEach(() => {
    getModelUnavailableReason.mockReset();
  });

  it("keeps a saved model its region doesn't serve and says why", () => {
    getModelUnavailableReason.mockReturnValue(
      "Not available in OpenRouter's EU region",
    );
    renderPicker(PROVIDER_MODEL_TYPE.OPENAI_GPT_4O);

    expect(getModelUnavailableReason).toHaveBeenCalledWith(
      PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
    );
    expect(screen.getByRole("combobox")).toHaveTextContent(
      PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
    );
    expect(screen.getByTestId("model-unavailable-reason")).toHaveTextContent(
      "Not available in OpenRouter's EU region",
    );
  });

  it("shows no reason for a model that runs", () => {
    renderPicker(PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5);

    expect(screen.queryByTestId("model-unavailable-reason")).toBeNull();
  });
});
