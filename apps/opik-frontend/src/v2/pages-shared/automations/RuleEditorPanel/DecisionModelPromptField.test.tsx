import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { useForm } from "react-hook-form";

import { DecisionModelSelect } from "./DecisionModelPromptField";
import { EvaluationRuleFormType } from "@/v2/pages-shared/automations/RuleEditorPanel/schema";
import {
  OpenRouterRegion,
  OpenRouterRegionInfo,
  PROVIDER_TYPE,
} from "@/types/providers";
import { TooltipProvider } from "@/ui/tooltip";

const { useOpenRouterRegion, providerKeys } = vi.hoisted(() => ({
  useOpenRouterRegion: vi.fn(),
  providerKeys: { content: [] as { provider: string }[] },
}));

vi.mock("@/api/provider-keys/useOpenRouterRegion", () => ({
  default: useOpenRouterRegion,
}));
vi.mock("@/api/provider-keys/useProviderKeys", () => ({
  default: () => ({ data: providerKeys, isPending: false }),
}));
vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({ permissions: { canUpdateAIProviders: true } }),
}));
vi.mock(
  "@/v2/pages-shared/llm/ManageAIProviderDialog/ManageAIProviderDialog",
  () => ({ default: () => null }),
);

const JEV_LATEST = "~typesafe/jev-latest";
const JEV_1_13 = "typesafe/jev-1.13";
const GEMINI_MODEL = "google/gemini-decision-1";
const OPEN_ROUTER_MODELS = [JEV_LATEST, JEV_1_13, GEMINI_MODEL];
const EU_REASON = "Not available in OpenRouter's EU region";

const openRouterModelsUnavailableIn = (
  unservedRegion: OpenRouterRegion,
  region: OpenRouterRegion = unservedRegion,
): OpenRouterRegionInfo => ({
  region,
  unavailable_decision_models: OPEN_ROUTER_MODELS.map((model) => ({
    model,
    region: unservedRegion,
  })),
});

const DecisionModelSelectInForm: React.FC<{ model: string }> = ({ model }) => {
  const form = useForm<EvaluationRuleFormType>({
    defaultValues: {
      llmJudgeDetails: { model },
    } as EvaluationRuleFormType,
  });
  return <DecisionModelSelect form={form} />;
};

const renderSelect = (model: string, regionInfo?: OpenRouterRegionInfo) => {
  useOpenRouterRegion.mockReturnValue({ data: regionInfo });
  render(
    <TooltipProvider>
      <DecisionModelSelectInForm model={model} />
    </TooltipProvider>,
  );
};

const openSelect = () =>
  fireEvent.keyDown(screen.getByRole("combobox"), { key: "Enter" });

beforeEach(() => {
  providerKeys.content = [
    { provider: PROVIDER_TYPE.OPEN_ROUTER },
    { provider: PROVIDER_TYPE.OPEN_AI },
  ];
});

describe("DecisionModelSelect on a regional OpenRouter setup", () => {
  it("disables OpenRouter models with the reason and keeps GPT 6 Luna", () => {
    renderSelect("gpt-6-luna", openRouterModelsUnavailableIn("eu"));
    openSelect();

    for (const model of OPEN_ROUTER_MODELS) {
      const option = screen.getByRole("option", {
        name: (accessibleName) => accessibleName.startsWith(model),
      });
      expect(option).toHaveAttribute("data-disabled");
      expect(option).toHaveTextContent(EU_REASON);
    }
    expect(
      screen.getByRole("option", { name: "GPT 6 Luna" }),
    ).not.toHaveAttribute("data-disabled");
  });

  it("still shows a saved Jev rule's model, with the reason next to it", () => {
    renderSelect(JEV_LATEST, openRouterModelsUnavailableIn("us"));

    expect(screen.getByRole("combobox")).toHaveTextContent(JEV_LATEST);
    expect(
      screen.getByText("Not available in OpenRouter's US region"),
    ).toBeInTheDocument();
  });

  it("names the server's decisions endpoint when only its URL is regional", () => {
    renderSelect(JEV_LATEST, openRouterModelsUnavailableIn("eu", "global"));

    expect(
      screen.getByText(
        "Not available: this server's OpenRouter Decisions endpoint is in the EU region",
      ),
    ).toBeInTheDocument();
    expect(screen.queryByText(EU_REASON)).toBeNull();
  });

  it.each<OpenRouterRegionInfo | undefined>([
    { region: "global", unavailable_decision_models: [] },
    { region: "unknown", unavailable_decision_models: [] },
    undefined,
  ])(
    "keeps OpenRouter models enabled when the server lists none (%j)",
    (regionInfo) => {
      renderSelect(JEV_LATEST, regionInfo);
      openSelect();

      for (const model of OPEN_ROUTER_MODELS) {
        expect(screen.getByRole("option", { name: model })).not.toHaveAttribute(
          "data-disabled",
        );
      }
      expect(screen.queryByText(/Not available in OpenRouter/)).toBeNull();
    },
  );
});

describe("DecisionModelSelect with no model picked", () => {
  it("explains why all OpenRouter models are blocked, and offers to connect OpenAI for GPT 6 Luna", () => {
    providerKeys.content = [{ provider: PROVIDER_TYPE.OPEN_ROUTER }];
    renderSelect("", openRouterModelsUnavailableIn("eu"));

    expect(screen.getByRole("combobox")).toHaveTextContent("Select a model");
    expect(
      screen.getByText(
        "OpenRouter decision models are not available in OpenRouter's EU region",
      ),
    ).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: "Connect OpenAI" }),
    ).toBeInTheDocument();
  });

  it("keeps OpenRouter as the provider when Gemini is available", () => {
    providerKeys.content = [{ provider: PROVIDER_TYPE.OPEN_ROUTER }];
    renderSelect("", {
      region: "eu",
      unavailable_decision_models: [
        { model: JEV_LATEST, region: "eu" },
        { model: JEV_1_13, region: "eu" },
      ],
    });

    expect(screen.queryByText(/not available/i)).toBeNull();
    expect(screen.queryByRole("button", { name: "Connect OpenAI" })).toBeNull();
    openSelect();
    expect(
      screen.getByRole("option", { name: GEMINI_MODEL }),
    ).not.toHaveAttribute("data-disabled");
  });

  it.each<OpenRouterRegionInfo | undefined>([
    { region: "global", unavailable_decision_models: [] },
    undefined,
  ])("adds no reason for %j", (regionInfo) => {
    renderSelect("", regionInfo);

    expect(
      screen.queryByText(/OpenRouter decision models are not available/),
    ).toBeNull();
  });
});
